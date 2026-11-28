/* Aether Control Cloud — client */
(() => {
  'use strict';

  const $ = (sel) => document.querySelector(sel);
  const el = (tag, cls, html) => {
    const node = document.createElement(tag);
    if (cls) node.className = cls;
    if (html != null) node.innerHTML = html;
    return node;
  };
  const esc = (s) =>
    String(s == null ? '' : s).replace(/[&<>"']/g, (c) => ({
      '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;',
    })[c]);

  const state = {
    key: localStorage.getItem('aether.key') || '',
    workspace: null,
    devices: [],
    commands: [],
    apps: [],
    appJobs: [],
    accountKey: localStorage.getItem('aether.account') || '',
    accountInfo: null,
    integrations: [],
    selected: null,
    view: 'overview',
    history: {},
    busy: false,
    timer: null,
  };

  // Boot marker: distinguishes "the script never ran" from "the script ran and
  // decided to show the gate". Cheap, and the only way to tell them apart from
  // the outside.
  window.__aetherBoot = 'v2.2';
  window.__aetherBootLog = [];
  const trace = (message) => {
    const line = `${new Date().toISOString().slice(11, 23)} ${message}`;
    window.__aetherBootLog.push(line);
    console.log('[boot]', line);
  };

  /* ------------------------------------------------------------ aurora */

  function aurora() {
    const canvas = $('#aurora');
    if (!canvas) return;
    const ctx = canvas.getContext('2d');
    const reduce = window.matchMedia('(prefers-reduced-motion: reduce)').matches;
    let w = 0, h = 0, dpr = 1, t = 0;

    const draw = () => {
      ctx.clearRect(0, 0, w, h);
      const step = 32;
      const cx = w * (0.5 + Math.sin(t * 0.00009) * 0.28);
      const cy = h * (0.45 + Math.cos(t * 0.00007) * 0.3);
      const reach = Math.max(w, h) * 0.62;
      for (let x = step / 2; x < w; x += step) {
        for (let y = step / 2; y < h; y += step) {
          const d = Math.hypot(x - cx, y - cy);
          const falloff = Math.max(0, 1 - d / reach);
          const alpha = 0.06 + falloff * falloff * 0.6;
          ctx.fillStyle = `rgba(245, 241, 232, ${alpha.toFixed(3)})`;
          ctx.fillRect(x, y, 1.7, 1.7);
        }
      }
    };

    // The dot grid is drawn in CSS pixels; the canvas is sized in device pixels.
    const resize = () => {
      dpr = Math.min(window.devicePixelRatio || 1, 2);
      w = canvas.clientWidth || window.innerWidth;
      h = canvas.clientHeight || window.innerHeight;
      canvas.width = Math.floor(w * dpr);
      canvas.height = Math.floor(h * dpr);
      ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
      draw();
    };

    const loop = () => {
      t += 16;
      draw();
      if (!reduce) requestAnimationFrame(loop);
    };

    resize();
    window.addEventListener('resize', resize);
    if (reduce) draw();
    else requestAnimationFrame(loop);
  }

  /* --------------------------------------------------------------- api */

  // Plans come from the relay, so nothing here hardcodes a price.
  async function renderBilling(view) {
    const slot = view.querySelector('#billing-slot');
    const budget = view.querySelector('#upload-budget');
    if (!slot) return;

    let info;
    try {
      const response = await fetch('/api/accounts/billing', {
        headers: { 'x-aether-account': state.accountKey },
      });
      info = await response.json();
      if (!response.ok) throw new Error(info.error || 'Could not load billing.');
    } catch (error) {
      slot.innerHTML = `<p class="fine">${esc(error.message || 'Could not load billing.')}</p>`;
      return;
    }

    const mb = (bytes) => `${Math.round(bytes / 1048576)} MB`;
    const plan = info.plans.find((item) => item.id === info.tier);
    if (budget && plan) budget.textContent = `${plan.uploads.files} files / ${mb(plan.uploads.bytes)}`;

    if (info.tier === 'pro') {
      slot.innerHTML = '<p class="fine">Pro is active. Nothing else to pay.</p>';
      return;
    }

    const pro = info.plans.find((item) => item.id === 'pro');
    if (!pro) return;

    if (!info.paypal.configured) {
      slot.innerHTML = `<p class="fine">Pro is $${pro.price.usd}/month, billed as a PayPal subscription.
        Billing is not configured on this deployment yet — add PAYPAL_CLIENT_ID, PAYPAL_SECRET and a
        PAYPAL_PRO_PLAN_ID (a subscription plan created in the PayPal dashboard), then reload.</p>`;
      return;
    }

    slot.innerHTML = '<div id="paypal-button"></div>';

    try {
      await loadPaypalSdk(info.paypal.clientId);
    } catch {
      slot.innerHTML = '<p class="fine">PayPal could not be loaded. Check the connection and reload.</p>';
      return;
    }

    if (!window.paypal) return;

    window.paypal
      .Buttons({
        style: { shape: 'pill', color: 'black', label: 'paypal', height: 38 },
        // A plan, not a price: PayPal charges it on the schedule defined there,
        // and the relay never has to remember to bill anyone again.
        createSubscription: (data, actions) =>
          actions.subscription.create({ plan_id: info.paypal.planId }),
        onApprove: async (data) => {
          try {
            const response = await fetch('/api/accounts/billing/confirm', {
              method: 'POST',
              headers: { 'content-type': 'application/json', 'x-aether-account': state.accountKey },
              body: JSON.stringify({ subscriptionId: data.subscriptionID, plan: 'pro' }),
            });
            const body = await response.json();
            if (!response.ok) throw new Error(body.error || 'The upgrade did not go through.');
            toast(`${pro.label} is active`);
            setTimeout(() => location.reload(), 900);
          } catch (error) {
            toast(error.message || 'The upgrade did not go through.', true);
          }
        },
      })
      .render('#paypal-button');
  }

  /**
   * The one setup command: the relay, the key, and the installer. The key is
   * handed to the installer, so it never asks for an account or a workspace.
   */
  function installCommand(key) {
    return `AETHER_URL=${location.origin} AETHER_WORKSPACE_KEY=${key} bash -c "$(curl -fsSL ${location.origin}/install.sh)"`;
  }

  function loadPaypalSdk(clientId) {
    if (window.paypal) return Promise.resolve();
    if (window.__paypalLoading) return window.__paypalLoading;
    window.__paypalLoading = new Promise((resolve, reject) => {
      const script = document.createElement('script');
      script.src = `https://www.paypal.com/sdk/js?client-id=${encodeURIComponent(clientId)}&currency=USD&intent=subscription&vault=true`;
      script.onload = () => resolve();
      script.onerror = () => reject(new Error('PayPal script failed to load'));
      document.head.appendChild(script);
    });
    return window.__paypalLoading;
  }

  async function api(path, options = {}) {
    const headers = { 'content-type': 'application/json', ...(options.headers || {}) };
    if (state.key) headers['x-aether-key'] = state.key;
    // A fetch that never settles used to leave boot() awaiting forever: no
    // error, no catch, gate stuck on screen with a perfectly valid key.
    const controller = new AbortController();
    const timer = setTimeout(() => controller.abort(), 12000);
    let response;
    try {
      response = await fetch(path, { ...options, headers, signal: controller.signal });
    } catch (error) {
      throw new Error(
        error.name === 'AbortError' ? 'The relay did not answer in time.' : 'Could not reach the relay.',
      );
    } finally {
      clearTimeout(timer);
    }
    const text = await response.text();
    let body = {};
    try {
      body = text ? JSON.parse(text) : {};
    } catch {
      throw new Error('The server returned an unexpected response.');
    }
    if (!response.ok) {
      const error = new Error(body.error || `Request failed (${response.status})`);
      error.status = response.status;
      throw error;
    }
    return body;
  }

  const fmtBytes = (n) => {
    if (!n && n !== 0) return '—';
    const units = ['B', 'KB', 'MB', 'GB', 'TB'];
    let i = 0;
    let v = Number(n);
    while (v >= 1024 && i < units.length - 1) { v /= 1024; i += 1; }
    return `${v >= 100 ? Math.round(v) : Math.round(v * 10) / 10} ${units[i]}`;
  };

  const fmtDuration = (sec) => {
    if (!sec && sec !== 0) return '—';
    const d = Math.floor(sec / 86400);
    const h = Math.floor((sec % 86400) / 3600);
    const m = Math.floor((sec % 3600) / 60);
    if (d > 0) return `${d}d ${h}h`;
    if (h > 0) return `${h}h ${m}m`;
    return `${m}m`;
  };

  const ago = (ms) => {
    if (!ms) return 'never';
    const s = Math.max(0, Math.floor((Date.now() - ms) / 1000));
    if (s < 5) return 'just now';
    if (s < 60) return `${s}s ago`;
    if (s < 3600) return `${Math.floor(s / 60)}m ago`;
    return `${Math.floor(s / 3600)}h ago`;
  };

  let toastTimer;
  function toast(message, bad = false) {
    const node = $('#toast');
    node.textContent = message;
    node.classList.toggle('bad', bad);
    node.classList.add('show');
    clearTimeout(toastTimer);
    toastTimer = setTimeout(() => node.classList.remove('show'), 3200);
  }

  function modal(html) {
    const wrap = $('#modal');
    $('#modal-card').innerHTML = html;
    wrap.hidden = false;
    wrap.onclick = (event) => { if (event.target === wrap) closeModal(); };
    return $('#modal-card');
  }
  function closeModal() { $('#modal').hidden = true; }

  /* -------------------------------------------------------------- gate */

  function showGate() {
    trace(`showGate() — key=${state.key ? state.key.slice(-6) : '(none)'}`);
    $('#gate').classList.remove('hidden');
    $('#app').classList.add('hidden');
    stopPolling();
  }

  async function enterApp() {
    trace('enterApp() — hiding gate');
    $('#gate').classList.add('hidden');
    $('#app').classList.remove('hidden');
    await refresh(true);
    trace('enterApp() — refresh returned');
    startPolling();
  }

  $('#create-form').addEventListener('submit', async (event) => {
    event.preventDefault();
    const name = $('#workspace-name').value.trim() || 'My Workspace';
    const button = event.target.querySelector('button');
    button.disabled = true;
    try {
      const body = await api('/api/workspaces', {
        method: 'POST',
        body: JSON.stringify({ name }),
      });
      state.key = body.apiKey;
      localStorage.setItem('aether.key', body.apiKey);
      state.workspace = body.workspace;
      await enterApp();
      toast('Workspace created. Copy your key from Keys.');
      setTimeout(() => showKeyOnce(body.apiKey), 700);
    } catch (error) {
      toast(error.message, true);
    } finally {
      button.disabled = false;
    }
  });

  $('#login-form').addEventListener('submit', async (event) => {
    event.preventDefault();
    const key = $('#login-key').value.trim();
    if (!key) return toast('Paste an API key first.', true);
    state.key = key;
    try {
      const me = await api('/api/me');
      localStorage.setItem('aether.key', key);
      state.workspace = me.workspace;
      await enterApp();
    } catch (error) {
      state.key = '';
      toast(error.message, true);
    }
  });

  $('#lock-btn').addEventListener('click', () => {
    localStorage.removeItem('aether.key');
    state.key = '';
    state.workspace = null;
    showGate();
  });

  function showKeyOnce(key) {
    const card = modal(`
      <h3>Your API key</h3>
      <p>This is the only time it is shown in full. It is stored hashed on the server.</p>
      <div class="key-box"><code>${esc(key)}</code></div>
      <div class="modal-actions">
        <button class="btn ghost" id="copy-once">Copy</button>
        <button class="btn primary" id="done-once">I saved it</button>
      </div>
    `);
    card.querySelector('#copy-once').onclick = () => copy(key);
    card.querySelector('#done-once').onclick = closeModal;
  }

  /**
   * Copy that also works where the async clipboard API is blocked — an embedded
   * preview iframe, an insecure origin, a denied permission. It selects the text
   * and asks the browser to copy the selection, so the button never just fails.
   */
  function copy(text) {
    const viaSelection = () => {
      const area = document.createElement('textarea');
      area.value = text;
      area.setAttribute('readonly', '');
      area.style.position = 'fixed';
      area.style.top = '-1000px';
      document.body.appendChild(area);
      area.select();
      area.setSelectionRange(0, text.length);
      let ok = false;
      try {
        ok = document.execCommand('copy');
      } catch {
        ok = false;
      }
      area.remove();
      if (ok) toast('Copied to clipboard');
      else toast('Clipboard blocked — open the setup page and press Ctrl+C.', true);
    };

    if (navigator.clipboard && window.isSecureContext) {
      navigator.clipboard.writeText(text).then(() => toast('Copied to clipboard'), viaSelection);
      return;
    }
    viaSelection();
  }

  /* ----------------------------------------------------------- refresh */

  async function refresh(initial = false) {
    if (state.busy) return;
    state.busy = true;
    try {
      const me = await api('/api/me');
      state.workspace = me.workspace;
      // The key in use is a key for this workspace: remember it, so the account
      // list can offer Open instead of "No key here" for the panel you are in.
      if (state.workspace && state.key && wsKeys()[state.workspace.id] !== state.key) {
        rememberWorkspaceKey(state.workspace.id, state.key);
      }
      state.devices = me.devices || [];
      if (!state.selected || !state.devices.some((d) => d.id === state.selected)) {
        state.selected = state.devices.length ? state.devices[0].id : null;
      }
      const commands = await api('/api/commands?limit=60');
      state.commands = commands.commands || [];
      try {
        const apps = await api('/api/apps');
        state.apps = apps.apps || [];
        const jobs = await api('/api/apps/jobs?limit=30');
        state.appJobs = jobs.jobs || [];
      } catch {
        state.apps = [];
        state.appJobs = [];
      }

      if (state.accountKey) {
        try {
          const info = await fetch('/api/accounts/me', {
            headers: { 'x-aether-account': state.accountKey },
          });
          state.accountInfo = info.ok ? await info.json() : null;
          const integrations = await fetch('/api/accounts/integrations', {
            headers: { 'x-aether-account': state.accountKey },
          });
          state.integrations = integrations.ok ? (await integrations.json()).integrations || [] : [];
        } catch {
          state.accountInfo = null;
          state.integrations = [];
        }
      }
      trackHistory();
      setLinkState(true);
      render(initial);
    } catch (error) {
      setLinkState(false);
      // A key can stop working while the panel is open (workspace deleted, key
      // rotated from another machine). Lock and say so: leaving the last render
      // on screen looks like the panel simply froze.
      if (error.status === 401) {
        stopPolling();
        localStorage.removeItem('aether.key');
        state.key = '';
        state.workspace = null;
        state.accountInfo = null;
        showGate();
        toast('That workspace key no longer works. Unlock with another key.', true);
      }
    } finally {
      state.busy = false;
    }
  }

  function trackHistory() {
    for (const device of state.devices) {
      const percent = device.stats && device.stats.cpu ? device.stats.cpu.percent : null;
      if (percent == null) continue;
      const series = state.history[device.id] || (state.history[device.id] = []);
      series.push(percent);
      if (series.length > 48) series.shift();
    }
  }

  function setLinkState(ok) {
    const node = $('#link-state');
    node.classList.toggle('live', ok && state.devices.some((d) => d.online));
    node.classList.toggle('down', !ok);
    node.querySelector('span').textContent = !ok
      ? 'offline'
      : state.devices.some((d) => d.online)
        ? 'relay live'
        : 'waiting for agent';
  }

  function startPolling() {
    stopPolling();
    state.timer = setInterval(() => refresh(false), 2000);
  }
  function stopPolling() {
    if (state.timer) clearInterval(state.timer);
    state.timer = null;
  }

  /* ------------------------------------------------------------ render */

  const selectedDevice = () => state.devices.find((d) => d.id === state.selected) || null;

  /**
   * Tween a gauge from where it was to where it is now, so a 2s poll reads as a
   * needle moving rather than a number snapping.
   */
  function tweenValue(el, from, to) {
    const decimals = Number(el.dataset.dec || 0);
    const started = performance.now();
    const duration = 700;
    const frame = (now) => {
      const progress = Math.min(1, (now - started) / duration);
      const eased = 1 - Math.pow(1 - progress, 3);
      el.innerHTML = `${(from + (to - from) * eased).toFixed(decimals)}<small>%</small>`;
      if (progress < 1) requestAnimationFrame(frame);
    };
    requestAnimationFrame(frame);
  }

  /**
   * The view title, animated word by word. Compared on text so a 2s poll is a
   * no-op and only a real navigation plays the entrance.
   */
  function setTitle(text) {
    const node = $('#title');
    if (!node || node.dataset.text === text) return;
    node.dataset.text = text;
    node.innerHTML = text
      .split(' ')
      .map((word, index) => `<span class="word" style="--w:${index}">${esc(word)}</span>`)
      .join(' ');
  }

  /* Webhook controls live on the Setup view. Kept on window so the inline
     buttons can reach them without a second event registry. */
  window.saveWebhook = async () => {
    const field = $('#hook-url');
    const note = $('#hook-state');
    const url = (field && field.value ? field.value : '').trim();
    if (!url) return;
    try {
      await api('/api/webhook', { method: 'PUT', body: JSON.stringify({ url }) });
      if (note) note.textContent = 'saved';
      field.value = url;
    } catch (error) {
      if (note) note.textContent = error.message || 'failed';
    }
  };

  window.testWebhook = async () => {
    const note = $('#hook-state');
    if (note) note.textContent = 'sending…';
    try {
      const result = await api('/api/webhook/test', { method: 'POST' });
      if (note) {
        note.textContent = result.ok
          ? `delivered · ${result.status} · ${result.ms}ms`
          : `rejected · ${result.status || result.error}`;
      }
      console.log('webhook test', result);
    } catch (error) {
      if (note) note.textContent = error.message || 'failed';
    }
  };

  window.clearWebhook = async () => {
    const note = $('#hook-state');
    try {
      await api('/api/webhook', { method: 'DELETE' });
      const field = $('#hook-url');
      if (field) field.value = '';
      if (note) note.textContent = 'not set';
    } catch (error) {
      if (note) note.textContent = error.message || 'failed';
    }
  };

  function render(initial = false) {
    if (!state.workspace) return;

    // Everything the poll changes is a number. Remember the previous ones and
    // the scroll offset, so the update is a continuation, not a redraw.
    // The page scrolls on the document, not on .main — preserve both so the
    // reading position survives a poll either way.
    const scroller = document.scrollingElement || document.documentElement;
    const scroll = scroller ? scroller.scrollTop : 0;
    const previous = {};
    document.querySelectorAll('[data-gauge]').forEach((g) => {
      previous[g.dataset.gauge] = Number(g.querySelector('.value')?.dataset.v ?? 0);
    });

    $('#rail-workspace').textContent = state.workspace.name;
    setTitle(
      {
        overview: 'Fleet',
        devices: 'Devices',
        console: 'Console',
        apps: 'Apps',
        account: 'Account',
        keys: 'Setup',
      }[state.view],
    );
    $('#crumb').textContent = {
      overview: 'Overview',
      devices: 'Registered machines',
      console: 'Command history',
      apps: 'Ecosystem',
      account: 'Unified account',
      keys: 'Connect · docs',
    }[state.view];

    renderPicker();
    if (state.view === 'overview') renderOverview();
    if (state.view === 'devices') renderDevices();
    if (state.view === 'console') renderConsole();
    if (state.view === 'apps') renderApps();
    if (state.view === 'account') renderAccount();
    if (state.view === 'keys') renderKeys();
    if (state.view === 'activity') renderActivity();

    if (initial) return;

    // Poll updates: no entrance animations replaying, no scroll jump, and the
    // gauges animate from their previous value.
    const view = document.querySelector(`#view-${state.view}`);
    if (!view) return;
    view.classList.add('no-anim');
    if (scroller) scroller.scrollTop = scroll;
    const inner = document.querySelector('.main');
    if (inner) inner.scrollTop = scroll;
    view.querySelectorAll('[data-gauge]').forEach((g) => {
      const el = g.querySelector('.value');
      if (!el) return;
      const to = Number(el.dataset.v ?? 0);
      const from = previous[g.dataset.gauge];
      if (Number.isFinite(from) && Math.abs(from - to) > 0.05) tweenValue(el, from, to);
    });
  }

  function renderPicker() {
    const node = $('#device-picker');
    if (state.devices.length < 2) { node.innerHTML = ''; return; }
    node.innerHTML = state.devices
      .map((d) => `<button class="chip ${d.id === state.selected ? 'is-active' : ''}" data-device="${esc(d.id)}">${esc(d.name)}</button>`)
      .join('');
    node.querySelectorAll('[data-device]').forEach((button) => {
      button.onclick = () => {
        state.selected = button.dataset.device;
        render();
      };
    });
  }

  function gauge(key, label, value, color) {
    const radius = 52;
    const circumference = 2 * Math.PI * radius;
    const clamped = Math.max(0, Math.min(100, Number(value) || 0));
    const offset = circumference * (1 - clamped / 100);
    const decimals = clamped < 10 ? 1 : 0;
    return `
      <div class="gauge" data-gauge="${key}">
        <svg viewBox="0 0 120 120" style="color:${color}">
          <circle class="track" cx="60" cy="60" r="${radius}" fill="none" stroke-width="8"/>
          <circle class="fill" cx="60" cy="60" r="${radius}" fill="none" stroke-width="8"
            stroke="${color}" stroke-dasharray="${circumference.toFixed(1)}"
            stroke-dashoffset="${offset.toFixed(1)}"
            transform="rotate(-90 60 60)"/>
        </svg>
        <div>
          <div class="value" data-v="${clamped}" data-dec="${decimals}">${clamped.toFixed(decimals)}<small>%</small></div>
        </div>
        <div class="label">${label}</div>
      </div>`;
  }

  function renderOverview() {
    const view = $('#view-overview');
    const device = selectedDevice();

    if (!device) {
      view.innerHTML = `
        <div class="empty">
          <strong>No machines yet</strong>
          Run the host agent with this workspace key and it will appear here in seconds.
          <div style="margin-top:18px"><button class="btn primary" id="go-keys">Show setup commands</button></div>
        </div>`;
      view.querySelector('#go-keys').onclick = () => navigate('keys');
      return;
    }

    const stats = device.stats || {};
    const cpu = stats.cpu || {};
    const memory = stats.memory || {};
    const disk = stats.disk || {};
    const series = state.history[device.id] || [];
    const recent = state.commands.filter((c) => c.deviceId === device.id).slice(0, 5);

    view.innerHTML = `
      <div class="grid two">
        <div class="card" style="--i:0">
          <div class="card-head">
            <div>
              <div class="card-title">${esc(device.name)}</div>
              <div class="card-sub">${esc(device.platform || '?')}/${esc(device.arch || '?')} · seen ${ago(device.lastSeen)}</div>
            </div>
            <span class="chip ${device.online ? 'is-active' : ''}">${device.online ? 'online' : 'offline'}</span>
          </div>
          <div class="gauges">
            ${gauge('cpu', 'CPU', cpu.percent, '#ffb454')}
            ${gauge('memory', 'Memory', memory.percent, '#ff7a6b')}
            ${gauge('disk', 'Disk', disk.percent, '#9be564')}
          </div>
        </div>

        <div class="card" style="--i:1">
          <div class="card-head">
            <div class="card-title">CPU load</div>
            <div class="card-sub">last ${series.length} samples</div>
          </div>
          <canvas class="spark" id="spark"></canvas>
          <div class="stat-row"><span>Uptime</span><span>${fmtDuration(stats.uptime)}</span></div>
          <div class="stat-row"><span>Cores</span><span>${esc(cpu.cores || '—')}</span></div>
          <div class="stat-row"><span>Load average</span><span>${(cpu.load || []).join('  ') || '—'}</span></div>
        </div>

        <div class="card" style="--i:2">
          <div class="card-head"><div class="card-title">Memory</div></div>
          <div class="big-number">${fmtBytes(memory.used)}<span class="unit"> / ${fmtBytes(memory.total)}</span></div>
          <div style="height:10px;border-radius:99px;background:rgba(255,255,255,.06);margin:16px 0 18px;overflow:hidden">
            <div style="height:100%;width:${Math.max(0, Math.min(100, memory.percent || 0))}%;border-radius:99px;background:linear-gradient(90deg,#ffb454,#9be564);transition:width .8s var(--ease)"></div>
          </div>
          <div class="stat-row"><span>Disk</span><span>${fmtBytes(disk.used)} / ${fmtBytes(disk.total)}</span></div>
          <div class="stat-row"><span>Kernel</span><span>${esc(stats.release || '—')}</span></div>
          <div class="stat-row"><span>Agent</span><span>v${esc((stats.agent && stats.agent.version) || '—')}</span></div>
        </div>

        <div class="card" style="--i:3">
          <div class="card-head">
            <div class="card-title">Quick actions</div>
            <button class="btn tiny ghost" id="all-actions">All</button>
          </div>
          <div class="actions" id="quick-actions"></div>
        </div>
      </div>

      <div class="card" style="--i:4;margin-top:16px">
        <div class="card-head"><div class="card-title">Recent activity</div><span class="card-sub">${recent.length} events</span></div>
        ${recent.length ? `<div class="log">${recent.map(logLine).join('')}</div>` : '<div class="empty" style="padding:26px">Nothing yet. Run an action.</div>'}
      </div>
    `;

    drawSpark(series);
    renderActionGrid(view.querySelector('#quick-actions'), device, true);
    view.querySelector('#all-actions').onclick = () => {
      const card = modal(`
        <h3>Actions on ${esc(device.name)}</h3>
        <p>Only ids from the agent's fixed catalog are accepted.</p>
        <div class="actions" id="modal-actions"></div>
        <div class="modal-actions"><button class="btn ghost" id="close-actions">Close</button></div>
      `);
      renderActionGrid(card.querySelector('#modal-actions'), device, false);
      card.querySelector('#close-actions').onclick = closeModal;
    };
  }

  function drawSpark(series) {
    const canvas = $('#spark');
    if (!canvas) return;
    const dpr = Math.min(window.devicePixelRatio || 1, 2);
    const w = canvas.clientWidth || 300;
    const h = 74;
    canvas.width = w * dpr;
    canvas.height = h * dpr;
    const ctx = canvas.getContext('2d');
    ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
    ctx.clearRect(0, 0, w, h);

    if (series.length < 2) {
      ctx.fillStyle = 'rgba(255,255,255,.25)';
      ctx.font = '12px sans-serif';
      ctx.fillText('collecting…', 8, h / 2);
      return;
    }

    const points = series.map((value, index) => ({
      x: (index / (series.length - 1)) * w,
      y: h - 6 - (Math.max(0, Math.min(100, value)) / 100) * (h - 14),
    }));

    const gradient = ctx.createLinearGradient(0, 0, 0, h);
    gradient.addColorStop(0, 'rgba(110,243,255,.35)');
    gradient.addColorStop(1, 'rgba(110,243,255,0)');

    ctx.beginPath();
    ctx.moveTo(points[0].x, h);
    for (const p of points) ctx.lineTo(p.x, p.y);
    ctx.lineTo(points[points.length - 1].x, h);
    ctx.closePath();
    ctx.fillStyle = gradient;
    ctx.fill();

    ctx.beginPath();
    points.forEach((p, i) => (i ? ctx.lineTo(p.x, p.y) : ctx.moveTo(p.x, p.y)));
    ctx.strokeStyle = '#ffb454';
    ctx.lineWidth = 2;
    ctx.lineJoin = 'round';
    ctx.shadowColor = 'rgba(110,243,255,.7)';
    ctx.shadowBlur = 10;
    ctx.stroke();

    const last = points[points.length - 1];
    ctx.beginPath();
    ctx.arc(last.x - 1, last.y, 3, 0, Math.PI * 2);
    ctx.fillStyle = '#eef1ff';
    ctx.fill();
  }

  function renderActionGrid(container, device, limit) {
    if (!container) return;
    const stats = device.stats || {};
    // Live only: the catalog is whatever this agent actually reported. No local
    // copy of the list, so the panel can never show an action the host lacks.
    const catalog = Array.isArray(stats.actions) ? stats.actions : [];
    if (!catalog.length) {
      container.innerHTML =
        '<div class="card-sub" style="padding:6px 2px">Waiting for this machine to report its action catalog.</div>';
      return;
    }
    const list = limit ? catalog.slice(0, 8) : catalog;
    container.innerHTML = list
      .map((a, i) => `<button class="action-btn" style="--i:${i}" data-action="${esc(a.id)}" data-label="${esc(a.label)}" data-confirm="${a.confirm ? 1 : 0}"><span class="dot"></span><span>${esc(a.label)}</span></button>`)
      .join('');

    container.querySelectorAll('[data-action]').forEach((button) => {
      button.onclick = () => {
        if (button.dataset.confirm === '1') {
          confirmAction(device, button.dataset.action, button.dataset.label, button);
        } else {
          runAction(device, button.dataset.action, button);
        }
      };
    });
  }

  function confirmAction(device, action, label, button) {
    const card = modal(`
      <h3>${esc(label)}?</h3>
      <p>This runs <code>${esc(action)}</code> on ${esc(device.name)} right now.</p>
      <div class="modal-actions">
        <button class="btn ghost" id="cancel">Cancel</button>
        <button class="btn danger" id="confirm">Run it</button>
      </div>
    `);
    card.querySelector('#cancel').onclick = closeModal;
    card.querySelector('#confirm').onclick = () => {
      closeModal();
      runAction(device, action, button);
    };
  }

  async function runAction(device, action, button) {
    if (!device) return;
    if (!device.online) return toast('That machine is offline right now.', true);
    if (button) button.classList.add('busy');
    try {
      await api(`/api/devices/${device.id}/command`, {
        method: 'POST',
        body: JSON.stringify({ action }),
      });
      toast(`${action} queued`);
      setTimeout(() => refresh(), 900);
      setTimeout(() => refresh(), 2400);
    } catch (error) {
      toast(error.message, true);
    } finally {
      setTimeout(() => button && button.classList.remove('busy'), 1500);
    }
  }

  function logLine(command, index) {
    const time = new Date(command.createdAt).toLocaleTimeString([], { hour: '2-digit', minute: '2-digit', second: '2-digit' });
    const status = command.status || 'queued';
    return `
      <div class="log-line ${esc(status)}" style="--i:${index || 0}">
        <div class="time">${time}</div>
        <div class="body"><span class="action">${esc(command.action)}</span> · ${esc(status)}${command.output ? `\n${esc(command.output)}` : ''}</div>
      </div>`;
  }

  function renderDevices() {
    const view = $('#view-devices');
    if (!state.devices.length) {
      view.innerHTML = `
        <div class="empty">
          <strong>No devices paired</strong>
          Start the agent with your workspace key to register this machine.
          <div style="margin-top:18px"><button class="btn primary" id="go-keys">Setup instructions</button></div>
        </div>`;
      view.querySelector('#go-keys').onclick = () => navigate('keys');
      return;
    }

    view.innerHTML = `<div class="grid two">${state.devices.map((device, i) => {
      const stats = device.stats || {};
      return `
        <div class="card" style="--i:${i}">
          <div class="card-head">
            <div>
              <div class="card-title">${esc(device.name)}</div>
              <div class="card-sub">${esc(device.platform || '?')} · ${esc(device.arch || '?')} · ${esc(stats.release || '')}</div>
            </div>
            <span class="chip ${device.online ? 'is-active' : ''}">${device.online ? 'online' : 'offline'}</span>
          </div>
          <div class="stat-row"><span>Device id</span><span style="font-family:var(--mono);font-size:11px">${esc(device.id)}</span></div>
          <div class="stat-row"><span>Last seen</span><span>${ago(device.lastSeen)}</span></div>
          <div class="stat-row"><span>Uptime</span><span>${fmtDuration(stats.uptime)}</span></div>
          <div class="stat-row"><span>CPU</span><span>${(stats.cpu && stats.cpu.percent) || 0}% · ${(stats.cpu && stats.cpu.cores) || 0} cores</span></div>
          <div class="stat-row"><span>Memory</span><span>${fmtBytes(stats.memory && stats.memory.used)} / ${fmtBytes(stats.memory && stats.memory.total)}</span></div>
          <div style="display:flex;gap:8px;margin-top:16px">
            <button class="btn tiny ghost" data-select="${esc(device.id)}">Open</button>
            <button class="btn tiny danger" data-remove="${esc(device.id)}">Remove</button>
          </div>
        </div>`;
    }).join('')}</div>`;

    view.querySelectorAll('[data-select]').forEach((button) => {
      button.onclick = () => {
        state.selected = button.dataset.select;
        navigate('overview');
      };
    });
    view.querySelectorAll('[data-remove]').forEach((button) => {
      button.onclick = async () => {
        const card = modal(`
          <h3>Remove device?</h3>
          <p>The agent keeps running but its token stops working until you re-register it.</p>
          <div class="modal-actions">
            <button class="btn ghost" id="cancel">Cancel</button>
            <button class="btn danger" id="confirm">Remove</button>
          </div>`);
        card.querySelector('#cancel').onclick = closeModal;
        card.querySelector('#confirm').onclick = async () => {
          closeModal();
          try {
            await api(`/api/devices/${button.dataset.remove}`, { method: 'DELETE' });
            toast('Device removed');
            refresh();
          } catch (error) {
            toast(error.message, true);
          }
        };
      };
    });
  }

  function renderConsole() {
    const view = $('#view-console');
    const list = state.commands;
    view.innerHTML = `
      <div class="card">
        <div class="card-head">
          <div class="card-title">Relay log</div>
          <div class="card-sub">${list.length} commands</div>
        </div>
        ${list.length ? `<div class="log">${list.map(logLine).join('')}</div>` : '<div class="empty">No commands yet.</div>'}
      </div>`;
  }

  function renderKeys() {
    const view = $('#view-keys');
    const key = state.key;
    const masked = key ? `${key.slice(0, 12)}${'•'.repeat(Math.max(0, key.length - 18))}${key.slice(-6)}` : '—';
    const origin = location.origin;

    view.innerHTML = `
      <div class="grid two">
        <div class="card" style="--i:0">
          <div class="card-head">
            <div class="card-title">Workspace API key</div>
            <span class="card-sub">hashed in D1</span>
          </div>
          <div class="key-box"><code id="key-text">${esc(masked)}</code></div>
          <div style="display:flex;gap:8px;margin-top:14px;flex-wrap:wrap">
            <button class="btn tiny ghost" id="reveal">Reveal</button>
            <button class="btn tiny ghost" id="copy">Copy</button>
            <button class="btn tiny danger" id="rotate">Rotate</button>
          </div>
          <p class="fine">Rotating invalidates the old key immediately — every agent using it must be re-registered.</p>
        </div>

        <div class="card" style="--i:1">
          <div class="card-head">
            <div class="card-title">Mode A · your own server</div>
            <span class="chip">no cloud</span>
          </div>
          <div class="code-block"><span class="cmt"># on the machine you want to control</span>
<span class="cmd">cd host-agent
node agent.js</span>

<span class="cmt"># it prints:  http://192.168.x.x:8787  +  a token</span>
<span class="cmt"># paste both into the Aether Control app → Local</span></div>
          <p class="fine">Runs the agent and the panel on your own network. No account, no Cloudflare, no internet.
          Same Wi-Fi only — the app talks straight to the agent.</p>
        </div>

        <div class="card" style="--i:2">
          <div class="card-head">
            <div class="card-title">Mode B · Cloudflare relay</div>
            <span class="chip is-active">this panel</span>
          </div>
          <div class="code-block"><span class="cmt"># one line: download, configure, stay connected</span>
<span class="cmd">${esc(installCommand(key || 'aeth_your_key'))}</span>

<span class="cmt"># or by hand, on the same machine</span>
<span class="cmd">AETHER_CLOUD_URL=${esc(origin)} \\
AETHER_CLOUD_KEY=${esc(key)} \\
node agent.js</span></div>
          <p class="fine">The agent polls every 2 seconds. No inbound port, no port forwarding, works behind CGNAT,
          and the panel reaches it from anywhere. This is the free tier: Workers + D1, no card.</p>
          <p class="fine"><a href="/setup#k=${esc(key || '')}" target="_blank" rel="noopener">Open the setup page →</a>
          (one key, a copy button that falls back to selecting the text)</p>
        </div>

        <div class="card" style="--i:3">
          <div class="card-head">
            <div class="card-title">Webhook</div>
            <span class="card-sub" id="hook-state">not set</span>
          </div>
          <div style="display:flex;gap:8px;flex-wrap:wrap;margin-top:12px">
            <input id="hook-url" placeholder="https://example.com/aether"
              style="flex:1;min-width:200px;background:rgba(255,255,255,.04);border:1px solid rgba(255,255,255,.14);border-radius:8px;padding:9px 11px;color:inherit;font:inherit;font-size:13px" />
            <button class="btn tiny" onclick="saveWebhook()">Save</button>
            <button class="btn tiny ghost" onclick="testWebhook()">Test</button>
            <button class="btn tiny ghost" onclick="clearWebhook()">Clear</button>
          </div>
          <p class="fine">A finished command POSTs JSON here: <code>event</code>, <code>action</code>,
          <code>status</code>, <code>output</code>, <code>device</code>. Delivery is capped at 4 seconds and
          failures are ignored, so a dead endpoint never stalls the agent.</p>
        </div>

        <div class="card" style="--i:3">
          <div class="card-head"><div class="card-title">Documents</div></div>
          <div class="stat-row"><span>1 · Pair the phone</span><span>address + token</span></div>
          <p class="fine" style="margin-top:6px">In the Aether Control app: <strong>Local</strong> takes the
          <code>http://…:8787</code> address and token the agent printed. <strong>Cloud</strong> takes
          <code>${esc(origin)}</code> and the workspace key above.</p>
          <div class="stat-row" style="margin-top:12px"><span>2 · Add a capability</span><span>manifest + handler</span></div>
          <div class="code-block" style="margin-top:8px"><span class="cmd">import { createApp } from './sdk/node/aether-app.mjs';

await createApp({ url, key, manifest, handlers });</span></div>
          <p class="fine">Anything that can hold a socket appears in the Apps tab with working buttons.
          See ECOSYSTEM.md for the manifest format.</p>
          <div class="stat-row" style="margin-top:12px"><span>3 · Nothing else</span><span>no port, no forward</span></div>
        </div>

        <div class="card" style="--i:2">
          <div class="card-head"><div class="card-title">API surface</div></div>
          <div class="stat-row"><span>GET /api/me</span><span>workspace + devices</span></div>
          <div class="stat-row"><span>GET /api/devices</span><span>fleet</span></div>
          <div class="stat-row"><span>POST /api/devices/:id/command</span><span>queue an action</span></div>
          <div class="stat-row"><span>GET /api/commands</span><span>history</span></div>
          <div class="stat-row"><span>POST /api/workspaces/rotate-key</span><span>new key</span></div>
          <p class="fine">Every call needs <code>X-Aether-Key: ${esc(key ? key.slice(0, 10) + '…' : 'aeth_…')}</code></p>
        </div>

        <div class="card" style="--i:3">
          <div class="card-head"><div class="card-title">Workspace</div></div>
          <div class="stat-row"><span>Name</span><span>${esc(state.workspace ? state.workspace.name : '—')}</span></div>
          <div class="stat-row"><span>ID</span><span style="font-family:var(--mono);font-size:11px">${esc(state.workspace ? state.workspace.id : '—')}</span></div>
          <div class="stat-row"><span>Devices</span><span>${state.devices.length}</span></div>
          <div class="stat-row"><span>Commands</span><span>${state.commands.length}</span></div>
        </div>
      </div>`;

    view.querySelector('#reveal').onclick = (event) => {
      const node = view.querySelector('#key-text');
      const shown = node.dataset.shown === '1';
      node.textContent = shown ? masked : key;
      node.dataset.shown = shown ? '0' : '1';
      event.target.textContent = shown ? 'Reveal' : 'Hide';
    };
    view.querySelector('#copy').onclick = () => copy(key);
    view.querySelector('#rotate').onclick = () => {
      const card = modal(`
        <h3>Rotate the API key?</h3>
        <p>The current key stops working instantly. Agents must be restarted with the new one.</p>
        <div class="modal-actions">
          <button class="btn ghost" id="cancel">Cancel</button>
          <button class="btn danger" id="confirm">Rotate</button>
        </div>`);
      card.querySelector('#cancel').onclick = closeModal;
      card.querySelector('#confirm').onclick = async () => {
        closeModal();
        try {
          const body = await api('/api/workspaces/rotate-key', { method: 'POST' });
          state.key = body.apiKey;
          localStorage.setItem('aether.key', body.apiKey);
          toast('New key generated');
          render();
          showKeyOnce(body.apiKey);
        } catch (error) {
          toast(error.message, true);
        }
      };
    };
  }

  /* --------------------------------------------------------------- apps */

  function renderApps() {
    const view = $('#view-apps');

    if (!state.apps.length) {
      view.innerHTML = `
        <div class="empty">
          <strong>No apps registered</strong>
          Anything that can hold a socket can publish capabilities here with a manifest —
          no inbound port, no webhook, no OAuth dance.
          <div style="margin-top:16px;text-align:left">
            <div class="code-block"><span class="cmt"># start the example capability provider</span>
<span class="cmd">AETHER_CLOUD_URL=${esc(location.origin)} \\
AETHER_CLOUD_KEY=${esc(state.key.slice(0, 10))}… \\
node examples/notes-app/app.mjs</span></div>
          </div>
        </div>`;
      return;
    }

    view.innerHTML = `<div class="grid two">${state.apps
      .map(
        (app, i) => `
        <div class="card" style="--i:${i}">
          <div class="card-head">
            <div>
              <div class="card-title">${esc(app.name)}</div>
              <div class="card-sub">${esc(app.slug)} · v${esc(app.version)}</div>
            </div>
            <div style="display:flex;align-items:center;gap:6px">
              <span class="chip ${app.online ? 'is-active' : ''}">${app.online ? 'online' : 'offline'}</span>
              <button class="icon-btn" data-remove-app="${esc(app.id)}" title="Unregister ${esc(app.name)}">
                <svg viewBox="0 0 24 24" fill="none" width="15" height="15"><path d="M6 6l12 12M18 6L6 18" stroke="currentColor" stroke-width="1.8" stroke-linecap="round"/></svg>
              </button>
            </div>
          </div>
          <p class="card-sub" style="margin-bottom:12px">${esc(app.description || 'No description')}</p>
          <div class="actions" id="app-actions-${esc(app.id)}"></div>
          <div class="log" style="margin-top:14px" id="app-jobs-${esc(app.id)}"></div>
        </div>`,
      )
      .join('')}</div>`;

    for (const app of state.apps) {
      const container = view.querySelector(`#app-actions-${app.id}`);
      if (container) {
        if (!app.actions.length) {
          container.innerHTML = '<div class="card-sub">This app declares no actions.</div>';
        } else {
          container.innerHTML = app.actions
            .map(
              (action, i) =>
                `<button class="action-btn" style="--i:${i}" data-appaction="${esc(action.id)}"><span class="dot"></span><span>${esc(action.label || action.id)}</span></button>`,
            )
            .join('');
          container.querySelectorAll('[data-appaction]').forEach((button) => {
            button.onclick = () => invokeApp(app, button.dataset.appaction, button);
          });
        }
      }

      const log = view.querySelector(`#app-jobs-${app.id}`);
      if (log) {
        const jobs = state.appJobs.filter((job) => job.appId === app.id).slice(0, 3);
        log.innerHTML = jobs
          .map((job, i) => {
            const time = new Date(job.createdAt).toLocaleTimeString([], {
              hour: '2-digit',
              minute: '2-digit',
              second: '2-digit',
            });
            return `<div class="log-line ${esc(job.status)}" style="--i:${i}" data-job="${esc(job.id)}"><div class="time">${time}</div><div class="body"><span class="action">${esc(job.action)}</span> · ${esc(job.status)}${job.output ? `\n${esc(job.output)}` : ''}</div></div>`;
          })
          .join('');
      }
    }
    // One delegated handler covers every card, so re-rendering never leaves a
    // button without a listener.
    view.onclick = (event) => {
      const remove = event.target.closest('[data-remove-app]');
      if (remove) {
        const app = state.apps.find((a) => a.id === remove.dataset.removeApp);
        if (app) removeApp(app);
        return;
      }
      const row = event.target.closest('[data-job]');
      if (row) {
        const job = state.appJobs.find((j) => j.id === row.dataset.job);
        if (job) showJob(job);
      }
    };
  }

  /**
   * Actions declare the fields they need in the manifest, so the panel asks for
   * them instead of invoking with an empty object and showing the app's error.
   */
  async function invokeApp(app, actionId, button) {
    if (!app.online) return toast(`${app.name} is not connected right now.`, true);
    const action = app.actions.find((a) => a.id === actionId);
    const fields =
      action && action.input && typeof action.input === 'object'
        ? Object.entries(action.input)
        : [];

    if (!fields.length) return sendInvoke(app, actionId, {}, button);

    const card = modal(`
      <h3>${esc(action.label || action.id)}</h3>
      <p>Runs <code>${esc(action.id)}</code> on ${esc(app.name)}.</p>
      <div class="gate-form" style="margin-top:16px">
        ${fields
          .map(
            ([key, type], i) => `
          <label class="field">
            <span>${esc(key)} <em class="micro">${esc(String(type))}</em></span>
            <input id="arg-${i}" autocomplete="off" placeholder="${esc(key)}">
          </label>`,
          )
          .join('')}
      </div>
      <div class="modal-actions">
        <button class="btn ghost" id="cancel">Cancel</button>
        <button class="btn primary" id="go">Run</button>
      </div>
    `);

    card.querySelector('#cancel').onclick = closeModal;
    card.querySelector('#go').onclick = () => {
      const input = {};
      fields.forEach(([key], i) => {
        input[key] = card.querySelector(`#arg-${i}`).value;
      });
      closeModal();
      sendInvoke(app, action.id, input, button);
    };
    const first = card.querySelector('input');
    if (first) first.focus();
  }

  async function sendInvoke(app, action, input, button) {
    if (button) button.classList.add('busy');
    try {
      await api(`/api/apps/${app.id}/invoke`, {
        method: 'POST',
        body: JSON.stringify({ action, input }),
      });
      toast(`${action} sent to ${app.name}`);
      // Poll a little harder for the next few seconds so the result lands while
      // the user is still looking at the card.
      setTimeout(() => refresh(), 500);
      setTimeout(() => refresh(), 1200);
      setTimeout(() => refresh(), 2400);
    } catch (error) {
      toast(error.message, true);
    } finally {
      setTimeout(() => button && button.classList.remove('busy'), 1500);
    }
  }

  function removeApp(app) {
    const card = modal(`
      <h3>Unregister ${esc(app.name)}?</h3>
      <p>Its actions disappear from this panel and its job history is deleted. The app itself keeps
      running and will re-register the next time it polls.</p>
      <div class="modal-actions">
        <button class="btn ghost" id="cancel">Cancel</button>
        <button class="btn danger" id="confirm">Unregister</button>
      </div>
    `);
    card.querySelector('#cancel').onclick = closeModal;
    card.querySelector('#confirm').onclick = async () => {
      closeModal();
      try {
        await api(`/api/apps/${app.id}`, { method: 'DELETE' });
        toast(`${app.name} unregistered`);
        refresh();
      } catch (error) {
        toast(error.message, true);
      }
    };
  }

  function showJob(job) {
    const card = modal(`
      <h3>${esc(job.action)}</h3>
      <p>${esc(job.status)} · ${new Date(job.createdAt).toLocaleString()}</p>
      <div class="code-block" style="margin-top:14px;max-height:46vh;overflow:auto"><span class="cmd">${esc(job.output || 'No output recorded.')}</span></div>
      <div class="modal-actions"><button class="btn ghost" id="close">Close</button></div>
    `);
    card.querySelector('#close').onclick = closeModal;
  }

  /* ---------------------------------------------------------- account */

  const wsKeys = () => {
    try {
      return JSON.parse(localStorage.getItem('aether.wskeys') || '{}');
    } catch {
      return {};
    }
  };

  function rememberWorkspaceKey(id, key) {
    const map = wsKeys();
    map[id] = key;
    localStorage.setItem('aether.wskeys', JSON.stringify(map));
  }

  function openWorkspace(id) {
    const key = wsKeys()[id];
    if (!key) return toast('That key is not stored on this browser. Create a new workspace here instead.', true);
    state.key = key;
    localStorage.setItem('aether.key', key);
    toast('Switching workspace…');
    setTimeout(() => window.location.reload(), 400);
  }

  function renderAccount() {
    const view = $('#view-account');

    if (!state.accountKey) {
      view.innerHTML = `
        <div class="empty">
          <strong>No account yet</strong>
          An account groups your workspaces and decides what you are entitled to — tier, subscription,
          how many machines. It does not replace the workspace key; it organises them.
          <div style="margin-top:18px;max-width:340px;margin-left:auto;margin-right:auto;text-align:left">
            <label class="field"><span>Account name</span>
              <input id="account-name" placeholder="Carl" autocomplete="off">
            </label>
            <label class="field"><span>Signup code</span>
              <input id="signup-code" type="password" placeholder="code from the deployment owner" autocomplete="off">
            </label>
          </div>
          <div style="margin-top:14px"><button class="btn primary" id="create-account">Create account</button></div>
        </div>`;

      view.querySelector('#create-account').onclick = async () => {
        const name = view.querySelector('#account-name').value.trim() || 'Personal';
        try {
          const response = await fetch('/api/accounts', {
            method: 'POST',
            headers: {
              'content-type': 'application/json',
              'x-aether-signup': view.querySelector('#signup-code').value.trim(),
            },
            body: JSON.stringify({ name }),
          });
          const body = await response.json();
          if (!response.ok) throw new Error(body.error || 'Could not create the account.');
          state.accountKey = body.accountKey;
          localStorage.setItem('aether.account', body.accountKey);
          toast('Account created');
          showKeyOnce(body.accountKey);
          refresh();
        } catch (error) {
          toast(error.message, true);
        }
      };
      return;
    }

    const info = state.accountInfo;
    if (!info) {
      view.innerHTML = '<div class="empty"><strong>Account unavailable</strong>Reload to try again.</div>';
      return;
    }

    const plan = info.plan || { label: 'Free', subscription: 'none', workspaces: 3, devices: 5, includes: [] };
    const keys = wsKeys();
    // A sandbox is extra: it is listed, but it does not use an allowance slot, so
    // counting it beside the plan reads as "4 of 3".
    const realWorkspaces = info.workspaces.filter((workspace) => !workspace.sandbox);

    view.innerHTML = `
      <div class="grid two">
        <div class="card" style="--i:0">
          <div class="card-head">
            <div>
              <div class="card-title">${esc(info.account.name)}</div>
              <div class="card-sub">account ${esc(info.account.id)}</div>
            </div>
            <span class="chip is-active">${esc(plan.label)}</span>
          </div>
          <div class="stat-row"><span>Tier</span><span>${esc(plan.label)}</span></div>
          <div class="stat-row"><span>Subscription</span><span>${plan.subscription === 'none' ? 'none — free tier' : esc(plan.subscription)}</span></div>
          <div class="stat-row"><span>Workspaces</span><span>${realWorkspaces.length} of ${plan.workspaces}</span></div>
          <div class="stat-row"><span>Upload budget</span><span id="upload-budget">—</span></div>
          <p class="fine" style="margin-top:12px">One upload budget per account, shared by every workspace,
          so adding workspaces cannot raise it.</p>
          <div id="billing-slot" style="margin-top:14px"></div>
          <div style="margin-top:14px;display:flex;gap:8px;flex-wrap:wrap">
            <button class="btn tiny ghost" id="copy-account">Copy account key</button>
            <button class="btn tiny ghost" id="sign-out-account">Sign out</button>
            <button class="btn tiny danger" id="delete-account">Delete account</button>
          </div>
        </div>

        <div class="card" style="--i:1">
          <div class="card-head"><div class="card-title">Included</div></div>
          ${(plan.includes || []).map((item) => `<div class="stat-row"><span>${esc(item)}</span><span>✓</span></div>`).join('')}
          <div class="stat-row"><span>Machines</span><span>up to ${plan.devices}</span></div>
        </div>

        <div class="card" style="--i:2">
          <div class="card-head">
            <div class="card-title">Workspaces</div>
            <span class="card-sub">${realWorkspaces.length}${realWorkspaces.length === info.workspaces.length ? '' : ' + sandbox'}</span>
          </div>
          ${info.workspaces
            .map((workspace) => {
              const left = workspace.sandbox && workspace.expiresAt
                ? Math.max(0, Math.round((workspace.expiresAt - Date.now()) / 1000))
                : 0;
              return `
            <div class="stat-row">
              <span>${esc(workspace.name)}<br><small style="color:var(--dim)">${workspace.sandbox ? '<span class="chip is-sandbox">sandbox</span> ' : ''}${workspace.devices} machine(s) · ${workspace.apps} app(s)${workspace.sandbox ? ` · resets in ${fmtDuration(left)}` : ''}</small></span>
              <span style="display:flex;gap:6px;flex-wrap:wrap;justify-content:flex-end">
                ${workspace.sandbox ? `<button class="btn tiny primary" data-pair-sandbox="${esc(workspace.id)}">Pair</button>` : ''}
                ${workspace.sandbox ? `<button class="btn tiny ghost" data-reset-sandbox="${esc(workspace.id)}">Reset</button>` : ''}
                <button class="btn tiny ghost" data-open-ws="${esc(workspace.id)}">${keys[workspace.id] ? 'Open' : 'No key here'}</button>
              </span>
            </div>`;
            })
            .join('') || '<p class="fine">No workspaces under this account yet.</p>'}
          <div style="margin-top:14px;display:flex;gap:8px">
            <input id="new-ws-name" placeholder="New workspace name" style="flex:1;min-width:0;background:rgba(255,255,255,.04);border:1px solid var(--line);border-radius:10px;padding:9px 11px;color:var(--text)">
            <button class="btn tiny primary" id="new-ws">Create</button>
            ${info.workspaces.some((workspace) => workspace.sandbox) ? '' : '<button class="btn tiny ghost" id="new-sandbox">Sandbox</button>'}
          </div>
          <p class="fine" style="margin-top:10px">A sandbox is a disposable workspace that expires after 24 hours.
          Reset empties it and keeps its key; it does not count against your workspace allowance.</p>
        </div>

        <div class="card" style="--i:3">
          <div class="card-head">
            <div class="card-title">Integrations</div>
            <span class="card-sub">${state.integrations.length}</span>
          </div>
          ${state.integrations.length
            ? state.integrations
                .map(
                  (app) => `<div class="stat-row"><span>${esc(app.name)}<br><small style="color:var(--dim)">${esc(app.workspace)} · ${app.actions.length} action(s)</small></span><span>${app.online ? 'live' : 'offline'}</span></div>`,
                )
                .join('')
            : '<p class="fine">Nothing connected yet. Anything registered through the ecosystem SDK shows up here across every workspace in this account.</p>'}
          <p class="fine" style="margin-top:12px">External services (GitHub, calendars, mail) are not wired up — the panel has no OAuth
          credentials for them, so it will not pretend to.</p>
        </div>
      </div>`;

    renderBilling(view);

    view.querySelector('#copy-account').onclick = () => {
      navigator.clipboard.writeText(state.accountKey).then(
        () => toast('Account key copied'),
        () => toast('Could not copy', true),
      );
    };
    view.querySelector('#sign-out-account').onclick = () => {
      localStorage.removeItem('aether.account');
      state.accountKey = '';
      state.accountInfo = null;
      renderAccount();
    };

    view.querySelector('#delete-account').onclick = () => {
      const count = info.workspaces.length;
      const card = modal(`
        <h3>Delete ${esc(info.account.name)}?</h3>
        <p>This removes the account and the ${count} workspace(s) it owns — every machine, command and
        registered app inside them. The workspace keys stop working immediately and cannot be restored.</p>
        <div class="modal-actions">
          <button class="btn ghost" id="cancel">Cancel</button>
          <button class="btn danger" id="confirm">Delete everything</button>
        </div>
      `);
      card.querySelector('#cancel').onclick = closeModal;
      card.querySelector('#confirm').onclick = async () => {
        closeModal();
        try {
          const response = await fetch('/api/accounts', {
            method: 'DELETE',
            headers: { 'x-aether-account': state.accountKey },
          });
          const body = await response.json();
          if (!response.ok) throw new Error(body.error || 'Could not delete the account.');
          localStorage.removeItem('aether.account');
          localStorage.removeItem('aether.wskeys');
          state.accountKey = '';
          state.accountInfo = null;
          toast(`Account deleted (${body.deletedWorkspaces} workspace(s))`);
          renderAccount();
        } catch (error) {
          toast(error.message, true);
        }
      };
    };
    view.querySelectorAll('[data-pair-sandbox]').forEach((button) => {
      button.onclick = async () => {
        button.disabled = true;
        try {
          const response = await fetch('/api/sandbox/pair', {
            method: 'POST',
            headers: { 'content-type': 'application/json', 'x-aether-account': state.accountKey },
            body: JSON.stringify({ workspaceId: button.dataset.pairSandbox }),
          });
          const body = await response.json();
          if (!response.ok) throw new Error(body.error || 'Could not pair the sandbox.');
          rememberWorkspaceKey(body.workspace.id, body.apiKey);
          const command = installCommand(body.apiKey);
          const card = modal(`
            <h3>Pair a machine with the sandbox</h3>
            <p>The sandbox was emptied and given a new key, so anything paired before cannot reconnect.
            Run this where the agent should live:</p>
            <div class="key-box"><code>${esc(command)}</code></div>
            <div class="modal-actions">
              <a class="btn ghost" href="/setup#k=${esc(body.apiKey)}" target="_blank" rel="noopener">Open setup page</a>
              <button class="btn ghost" id="copy-pair">Copy command</button>
              <button class="btn primary" id="done-pair">Done</button>
            </div>
          `);
          card.querySelector('#copy-pair').onclick = () => copy(command);
          card.querySelector('#done-pair').onclick = () => {
            closeModal();
            refresh();
          };
        } catch (error) {
          toast(error.message, true);
        } finally {
          button.disabled = false;
        }
      };
    });
    view.querySelectorAll('[data-reset-sandbox]').forEach((button) => {
      button.onclick = async () => {
        button.disabled = true;
        try {
          const response = await fetch('/api/sandbox/reset', {
            method: 'POST',
            headers: { 'content-type': 'application/json', 'x-aether-account': state.accountKey },
            body: JSON.stringify({ workspaceId: button.dataset.resetSandbox }),
          });
          const body = await response.json().catch(() => ({}));
          if (!response.ok) throw new Error(body.error || 'Could not reset the sandbox.');
          toast('Sandbox reset');
          refresh();
        } catch (error) {
          toast(error.message, true);
          button.disabled = false;
        }
      };
    });
    const newSandbox = view.querySelector('#new-sandbox');
    if (newSandbox) {
      newSandbox.onclick = async () => {
        newSandbox.disabled = true;
        try {
          const response = await fetch('/api/sandbox', {
            method: 'POST',
            headers: { 'content-type': 'application/json', 'x-aether-account': state.accountKey },
            body: '{}',
          });
          const body = await response.json();
          if (!response.ok) throw new Error(body.error || 'Could not create the sandbox.');
          rememberWorkspaceKey(body.workspace.id, body.apiKey);
          toast('Sandbox created — it expires in 24 hours');
          showKeyOnce(body.apiKey);
          refresh();
        } catch (error) {
          toast(error.message, true);
          newSandbox.disabled = false;
        }
      };
    }
    view.querySelectorAll('[data-open-ws]').forEach((button) => {
      button.onclick = () => openWorkspace(button.dataset.openWs);
    });
    view.querySelector('#new-ws').onclick = async () => {
      const name = view.querySelector('#new-ws-name').value.trim() || 'Workspace';
      try {
        const response = await fetch('/api/accounts/workspaces', {
          method: 'POST',
          headers: { 'content-type': 'application/json', 'x-aether-account': state.accountKey },
          body: JSON.stringify({ name }),
        });
        const body = await response.json();
        if (!response.ok) throw new Error(body.error || 'Could not create the workspace.');
        rememberWorkspaceKey(body.workspace.id, body.apiKey);
        toast(`${body.workspace.name} created`);
        showKeyOnce(body.apiKey);
        refresh();
      } catch (error) {
        toast(error.message, true);
      }
    };
  }

  /* -------------------------------------------------------------- nav */

  function navigate(view) {
    state.view = view;
    document.querySelectorAll('.nav-item').forEach((item) => {
      item.classList.toggle('is-active', item.dataset.view === view);
    });
    document.querySelectorAll('.view').forEach((node) => {
      node.classList.toggle('is-active', node.id === `view-${view}`);
    });
    render();
  }

  document.querySelectorAll('.nav-item').forEach((item) => {
    item.addEventListener('click', () => navigate(item.dataset.view));
  });

  $('#refresh-btn').addEventListener('click', async (event) => {
    const button = event.currentTarget;
    button.classList.add('spinning');
    await refresh();
    setTimeout(() => button.classList.remove('spinning'), 700);
  });

  document.addEventListener('keydown', (event) => {
    if (event.key === 'Escape') closeModal();
    if (event.key === 'r' && (event.metaKey || event.ctrlKey)) {
      event.preventDefault();
      refresh();
    }
  });

  /* ------------------------------------------------------------- boot */

  // Decorative only. It threw a ReferenceError once and took the entire panel
  // down with it — the gate stayed up because boot() never ran. Never again.
  try {
    aurora();
  } catch (error) {
    console.warn('background layer failed to start:', error.message);
  }

  /* ----------------------------------------------------------- activity */

  const timeAgo = (at) => {
    const diff = Date.now() - (at || 0);
    if (diff < 45 * 1000) return 'just now';
    if (diff < 60 * 60 * 1000) return `${Math.round(diff / 60000)}m ago`;
    if (diff < 24 * 60 * 60 * 1000) return `${Math.round(diff / 3600000)}h ago`;
    return `${Math.round(diff / 86400000)}d ago`;
  };

  function activityRow(event) {
    if (event.kind === 'command') {
      const state = event.status === 'done' ? 'ok' : event.status === 'error' ? 'bad' : 'wait';
      return {
        tone: state,
        title: `${event.action}`,
        detail: `command ${event.status}`,
        at: timeAgo(event.at),
      };
    }
    if (event.kind === 'upload') {
      return {
        tone: 'ok',
        title: 'File stored',
        detail: `${Math.max(1, Math.round(event.bytes / 1024))} KB · ${event.type}`,
        at: timeAgo(event.at),
      };
    }
    return {
      tone: 'idle',
      title: event.name || 'Machine',
      detail: `paired${event.platform ? ' · ' + event.platform : ''}`,
      at: timeAgo(event.at),
    };
  }

  let activityFetchedAt = 0;

  async function renderActivity() {
    const view = document.querySelector('#view-activity');
    if (!view) return;

    // The poll redraws every 2s; a feed does not need re-sorting that often.
    if (Date.now() - activityFetchedAt < 5000 && view.querySelector('.feed-row')) return;

    view.innerHTML = `
      <div class="card">
        <div class="card-head">
          <div>
            <div class="card-title">Activity</div>
            <div class="card-sub">commands, uploads and machines</div>
          </div>
          <button class="btn tiny ghost" id="activity-refresh">Refresh</button>
        </div>
        <div class="feed" id="feed" aria-live="polite">
          ${'<div class="feed-row is-loading"></div>'.repeat(5)}
        </div>
      </div>`;

    view.querySelector('#activity-refresh').onclick = () => {
      activityFetchedAt = 0;
      renderActivity();
    };

    try {
      const body = await api('/api/activity');
      activityFetchedAt = Date.now();
      const events = body.events || [];
      const feed = view.querySelector('#feed');
      if (!feed) return;

      if (!events.length) {
        feed.innerHTML = '<p class="fine">Nothing has happened in this workspace yet. Run an action and it lands here.</p>';
        return;
      }

      feed.innerHTML = events
        .map((event, index) => {
          const row = activityRow(event);
          return `
            <div class="feed-row tone-${row.tone}" style="--d:${index * 32}ms">
              <span class="feed-dot" aria-hidden="true"></span>
              <span class="feed-main">
                <span class="feed-title">${esc(row.title)}</span>
                <span class="feed-detail">${esc(row.detail)}</span>
              </span>
              <span class="feed-when">${esc(row.at)}</span>
            </div>`;
        })
        .join('');
    } catch (error) {
      const feed = view.querySelector('#feed');
      if (feed) feed.innerHTML = `<p class="fine">${esc(error.message || 'Could not load activity.')}</p>`;
    }
  }

  /* ----------------------------------------------------- command palette */

  function setupPalette() {
    const shell = document.createElement('div');
    shell.className = 'palette';
    shell.hidden = true;
    shell.innerHTML = `
      <div class="palette-card" role="dialog" aria-modal="true" aria-label="Command palette">
        <input class="palette-input" id="palette-input" placeholder="Jump to a view or run a command…"
               autocomplete="off" spellcheck="false" />
        <div class="palette-list" id="palette-list"></div>
        <div class="palette-foot"><span>↑ ↓ move</span><span>↵ open</span><span>esc close</span></div>
      </div>`;
    document.body.appendChild(shell);

    const input = shell.querySelector('#palette-input');
    const list = shell.querySelector('#palette-list');
    let cursor = 0;
    let shown = [];

    const commands = () => [
      { label: 'Overview', kind: 'view', run: () => navigate('overview') },
      { label: 'Devices', kind: 'view', run: () => navigate('devices') },
      { label: 'Console', kind: 'view', run: () => navigate('console') },
      { label: 'Apps', kind: 'view', run: () => navigate('apps') },
      { label: 'Account', kind: 'view', run: () => navigate('account') },
      { label: 'Activity', kind: 'view', run: () => navigate('activity') },
      { label: 'Setup', kind: 'view', run: () => navigate('keys') },
      { label: 'Refresh now', kind: 'action', run: () => refresh(true) },
      {
        label: 'Copy workspace key',
        kind: 'action',
        run: () =>
          navigator.clipboard.writeText(state.key).then(
            () => toast('Workspace key copied'),
            () => toast('Could not copy', true),
          ),
      },
      { label: 'New chat in the AI app', kind: 'hint', run: () => toast('Open the Aether AI app to start a chat') },
    ];

    function draw() {
      const query = input.value.trim().toLowerCase();
      shown = commands().filter((item) => item.label.toLowerCase().includes(query));
      cursor = Math.min(cursor, Math.max(0, shown.length - 1));

      list.innerHTML = shown
        .map(
          (item, index) => `
          <button class="palette-item${index === cursor ? ' is-active' : ''}" data-index="${index}">
            <span>${esc(item.label)}</span>
            <kbd>${esc(item.kind)}</kbd>
          </button>`,
        )
        .join('');

      list.querySelectorAll('.palette-item').forEach((node) => {
        node.onclick = () => run(Number(node.dataset.index));
      });
    }

    function run(index) {
      const item = shown[index];
      if (!item) return;
      close();
      // Let the overlay fade before the view swaps, so the two motions don't
      // fight over the same frame.
      setTimeout(item.run, 90);
    }

    function open() {
      shell.hidden = false;
      input.value = '';
      cursor = 0;
      draw();
      requestAnimationFrame(() => {
        shell.classList.add('is-open');
        input.focus();
      });
    }

    function close() {
      shell.classList.remove('is-open');
      setTimeout(() => {
        shell.hidden = true;
      }, 160);
    }

    input.addEventListener('input', () => {
      cursor = 0;
      draw();
    });

    input.addEventListener('keydown', (event) => {
      if (event.key === 'ArrowDown') {
        event.preventDefault();
        cursor = Math.min(cursor + 1, shown.length - 1);
        draw();
      } else if (event.key === 'ArrowUp') {
        event.preventDefault();
        cursor = Math.max(cursor - 1, 0);
        draw();
      } else if (event.key === 'Enter') {
        event.preventDefault();
        run(cursor);
      }
    });

    shell.addEventListener('click', (event) => {
      if (event.target === shell) close();
    });

    document.addEventListener('keydown', (event) => {
      if ((event.metaKey || event.ctrlKey) && event.key.toLowerCase() === 'k') {
        event.preventDefault();
        if (shell.hidden) open();
        else close();
        return;
      }
      if (event.key === 'Escape' && !shell.hidden) close();
    });
  }

  setupPalette();

  async function boot() {
    trace(`boot() — key=${state.key ? state.key.slice(-6) : '(none)'} len=${state.key.length}`);
    if (!state.key) return showGate();

    for (let attempt = 0; attempt < 3; attempt += 1) {
      try {
        const me = await api('/api/me');
        trace(`attempt ${attempt} → 200, workspace=${me.workspace ? me.workspace.name : '(none)'}`);
        state.workspace = me.workspace;
        await enterApp();
        return;
      } catch (error) {
        trace(`attempt ${attempt} → status=${error.status || '(none)'} msg=${error.message}`);
        // Only a rejected key is a reason to throw the user out.
        if (/401|invalid/i.test(error.message || '')) {
          localStorage.removeItem('aether.key');
          state.key = '';
          showGate();
          toast('Your key is no longer valid. Unlock again.', true);
          return;
        }
        if (attempt < 2) {
          await new Promise((resolve) => setTimeout(resolve, 700 * (attempt + 1)));
          continue;
        }
        // Unreachable, not unauthorised: keep the key and show the app, which
        // reports its own connection state in the header.
        toast("Can't reach the relay — retrying in the background.", true);
        enterApp();
      }
    }
  }

  boot();

  // Watchdog: if the script loaded but nothing ever resolved, try again rather
  // than leaving the gate up while the key is valid.
  setTimeout(() => {
    if (state.key && !state.workspace && !$('#gate').classList.contains('hidden')) boot();
  }, 15000);
})();

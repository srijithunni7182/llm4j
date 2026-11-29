// BusinessDrive console: the v3 tile field over BusinessDrive's own API. Plain JavaScript, no dependencies.
// Every value from the server is escaped before it reaches the page; the token lives in this tab's session only.
'use strict';
(() => {
  const TOKEN_KEY = 'bd.token';
  const POLL_MS = 15000;
  const FAST_MS = 1500;
  const FAST_FOR_MS = 20000;
  const TILE_IDS = ['value', 'decide', 'agents', 'trace', 'pipeline', 'people', 'trust', 'ledger', 'system'];
  const PRIMARY = ['value', 'decide', 'agents'];

  const S = {
    token: read(TOKEN_KEY),
    workspaces: [],
    ws: null,
    state: null,
    failedAt: null,
    pinned: { primary: 'value', secondary: null },
    hover: { primary: null, secondary: null },
    pick: 0,
    audit: null,
    shown: '',
    fastUntil: 0,
    lastPoll: 0,
  };

  const $ = (id) => document.getElementById(id);
  const esc = (v) => String(v ?? '').replace(/[&<>"']/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c]));
  const num = (n) => Number(n || 0).toLocaleString('en-GB');
  const usd = (n) => {
    const v = Number(n || 0);
    if (v >= 1000) return '$' + (v / 1000).toFixed(v >= 100000 ? 0 : 1).replace('.0', '') + 'k';
    return '$' + v.toFixed(2).replace(/\.00$/, '');
  };
  const time = (iso) => { const d = new Date(iso); return isNaN(d) ? '' : d.toLocaleString('en-GB', { weekday: 'short', day: 'numeric', month: 'short', hour: '2-digit', minute: '2-digit' }); };
  const hhmm = (d) => d.toLocaleTimeString('en-GB', { hour: '2-digit', minute: '2-digit' });
  const cap = (s) => s ? s[0].toUpperCase() + s.slice(1) : s;
  const CHANNEL_NAMES = { linkedin: 'LinkedIn', x: 'X', facebook: 'Facebook', blog: 'Blog', email: 'Email', outreach: 'Outreach', untracked: 'Untracked' };
  const channel = (c) => CHANNEL_NAMES[c] || cap(c);
  const fuelText = (n) => S.state && S.state.fuel.priced === false ? 'unpriced' : usd(n);
  const has = (role) => !!(S.state && S.state.workspace.user.roles.includes(role));

  function read(key) { try { return sessionStorage.getItem(key) || ''; } catch (e) { return ''; } }
  function write(key, value) { try { value ? sessionStorage.setItem(key, value) : sessionStorage.removeItem(key); } catch (e) { /* storage blocked: the token lasts this page only */ } }

  // ---- the API

  async function api(path, body) {
    const res = await fetch(path, {
      method: body === undefined ? 'GET' : 'POST',
      headers: Object.assign({ Authorization: 'Bearer ' + S.token }, body === undefined ? {} : { 'Content-Type': 'application/json' }),
      body: body === undefined ? undefined : JSON.stringify(body),
      cache: 'no-store',
    });
    const data = await res.json().catch(() => ({}));
    if (!res.ok) { const err = new Error(data.error || ('the server answered ' + res.status)); err.status = res.status; throw err; }
    return data;
  }

  async function load(quiet) {
    try {
      const next = await api('/api/workspaces/' + encodeURIComponent(S.ws) + '/state');
      const failed = S.failedAt;
      S.failedAt = null;
      // a refresh that changed nothing keeps the page as it is, so focus and hover stay put
      const fingerprint = JSON.stringify(Object.assign({}, next, { asOf: '' }));
      if (quiet && !failed && fingerprint === S.shown) return;
      S.shown = fingerprint;
      S.state = next;
    } catch (e) {
      if (e.status === 403) return signOut('That token is not valid here. Sign in again.');
      S.failedAt = new Date();
      if (!S.state) return renderError(e.message);
    }
    render();
  }

  // ---- sign-in

  function renderSignIn(message) {
    $('app').dataset.sendState = 'live';
    $('spine').innerHTML = spineBrand();
    $('stage').innerHTML = `<form class="signin" id="signin">
        <span class="label">BusinessDrive</span>
        <h1 class="title">Sign in with your token</h1>
        <p class="cap">Your admin gave you a token (it starts with <span class="mono">bd_</span>). It stays in this browser tab only.</p>
        ${message ? `<p class="held" role="alert">${esc(message)}</p>` : ''}
        <label class="label" for="tok">Token</label>
        <input id="tok" type="password" autocomplete="off" spellcheck="false" required>
        <button class="btn btn--value btn--lg" type="submit">Sign in</button>
      </form>`;
    $('tok').focus();
    $('signin').addEventListener('submit', async (e) => {
      e.preventDefault();
      S.token = $('tok').value.trim();
      try {
        S.workspaces = await api('/api/workspaces');
        write(TOKEN_KEY, S.token);
        S.ws = S.workspaces[0].id;
        await load();
      } catch (err) {
        S.token = '';
        renderSignIn(err.status === 403 ? 'That token is not valid.' : err.message);
      }
    });
  }

  function signOut(message) {
    S.token = ''; S.state = null; write(TOKEN_KEY, '');
    renderSignIn(message);
  }

  function renderError(message) {
    $('stage').innerHTML = `<div class="signin"><h1 class="title">BusinessDrive can't be reached</h1><p class="cap">${esc(message)}</p><button class="btn" type="button" data-act="retry">Retry</button></div>`;
  }

  // ---- the spine

  function spineBrand() {
    return `<svg width="30" height="30" viewBox="0 0 16 16" aria-hidden="true"><path d="M8 1 15 8 8 15 1 8z" fill="var(--bd-color-value)"></path><path d="M8 4.5 11.5 8 8 11.5 4.5 8z" fill="var(--bd-color-spine)"></path></svg>
      <span class="wordmark">BusinessDrive</span>`;
  }

  function renderSpine() {
    const st = S.state, w = st.workspace, f = st.fuel, frozen = w.sendState === 'frozen';
    $('app').dataset.sendState = w.sendState;
    $('spine').innerHTML = spineBrand() + `
      <button class="sq" type="button" data-act="workspace" aria-label="Workspace: ${esc(w.name)}.${S.workspaces.length > 1 ? ' Switch workspace' : ''}">${esc(w.short)}</button>
      <span class="vert muted">${esc(w.name)}</span>
      <div class="spine__foot">
        ${frozen ? '<span class="vert frozen-label" role="status">* Sends frozen</span>' : '<span class="live"><i aria-hidden="true"></i>Live</span>'}
        <svg width="40" height="40" viewBox="0 0 40 40" role="img" aria-label="Fuel ${f.pct} percent of the monthly allowance used"><circle cx="20" cy="20" r="16" fill="none" stroke="var(--bd-color-fuel-track)" stroke-width="4"></circle><circle cx="20" cy="20" r="16" fill="none" stroke="${f.pct >= f.alertPct ? 'var(--bd-color-warning)' : 'var(--bd-color-value)'}" stroke-width="4" stroke-dasharray="${f.pct} 100" pathLength="100" transform="rotate(-90 20 20)" stroke-linecap="round"></circle></svg>
        <button class="sq" type="button" data-act="theme" aria-label="Switch theme">◐</button>
        <span class="vert muted mono clock">${esc(new Date().toLocaleString('en-GB', { weekday: 'short', day: 'numeric', month: 'short', hour: '2-digit', minute: '2-digit' }))}</span>
        <button class="sq" type="button" data-act="signout" aria-label="${esc(w.user.name)}. Sign out">${esc(w.user.initials)}</button>
      </div>`;
  }

  // ---- tiles: what each shows at rest, and what slides in

  function tiles() {
    const st = S.state, v = st.value, ag = st.agents, dec = st.decide;
    const running = ag.filter((a) => a.state === 'running');
    const waiting = dec.length;
    const mine = dec.filter((d) => d.canAnswer).length;
    const traced = st.leads.filter((l) => l.trail.length).length;
    const acting = st.trust.filter((t) => t.level === 'acts').length;
    const channels = st.trust.filter((t) => t.channel !== 'email').length;
    return {
      value: { label: 'Value · ' + monthName(st.fuel.month), metric: num(v.leadsMonth), cap: 'leads this month',
        sub: v.costPerLeadUsd != null ? usd(v.costPerLeadUsd) + ' per lead' : 'no leads yet', subClass: v.costPerLeadUsd != null ? 'gold' : '' },
      decide: { label: 'Decide', metric: String(waiting), cap: waiting === 1 ? 'waiting on people' : 'waiting on people',
        sub: waiting ? mine + ' for you to answer' : 'nothing waiting' },
      agents: { label: 'Agents', metric: String(ag.length), cap: 'at work',
        sub: running.length ? '● ' + running.map((a) => a.id).join(', ') + ' running' : ag.some((a) => a.state === 'waiting') ? 'publisher waiting on people' : 'all idle', subClass: running.length ? 'agent' : '' },
      trace: { label: 'Trace', metric: num(traced), cap: 'leads traced to a source' },
      pipeline: { label: 'Pipeline', metric: num(v.leadsMonth), cap: 'leads · ' + num(v.clicksMonth) + ' clicks' },
      people: { label: 'People', metric: num(st.people.optedIn), cap: 'opted in' },
      trust: { label: 'Trust', metric: acting + '/' + channels, cap: 'channels post on their own' },
      ledger: { label: 'Ledger', metric: num(st.ledger.sendsWeek), cap: st.ledger.unconfirmed ? st.ledger.unconfirmed + ' may not have been sent' : 'sends this week', uncertain: st.ledger.unconfirmed > 0 },
      system: { label: 'System', metric: st.fuel.pct + '%', cap: 'fuel used' },
    };
  }

  function monthName(ym) {
    const [y, m] = String(ym).split('-').map(Number);
    return new Date(Date.UTC(y, (m || 1) - 1, 1)).toLocaleString('en-GB', { month: 'long', timeZone: 'UTC' });
  }

  function detail(id) {
    const st = S.state;
    switch (id) {
      case 'value': {
        const v = st.value;
        return `<p class="serif" style="font-size:30px;line-height:36px">${v.leadsMonth ? `${num(v.leadsMonth)} leads this month, <i class="gold">${v.costPerLeadUsd != null ? usd(v.costPerLeadUsd) : ''}</i> each.` : 'No leads yet this month.'}</p>
          <div style="display:flex;gap:32px;flex-wrap:wrap">${[[num(v.clicksMonth), 'clicks on tracked links'], [fuelText(v.spentUsd), 'fuel spent'], [num(v.leadsWeek), 'leads this week']]
            .map(([a, b]) => `<span><span class="serif" style="font-size:40px;line-height:44px;display:block">${esc(a)}</span><span class="cap muted">${esc(b)}</span></span>`).join('')}</div>
          <p class="cap" style="margin-top:auto">Pipeline and deals need a CRM; none is connected. Leads come from the tracked links.</p>`;
      }
      case 'decide': {
        const d = st.decide.find((x) => x.draft) || st.decide[0];
        if (!d) return '<p class="empty">Nothing is waiting. When a channel needs your approval, the exact text appears here.</p>';
        return `<span class="label">Next · ${esc(kindLabel(d))}</span>${paper(d, true)}
          <div style="display:flex;gap:8px">${answerButtons(d, false)}</div>`;
      }
      case 'agents':
        return st.agents.map((a) => `<div class="line"><span class="mono agent" style="width:110px">${esc(a.name)}</span><span style="flex:1">${esc(a.headline)}</span>${status(a.state)}</div>`).join('')
          + (has('admin') ? `<div style="margin-top:auto">${stopButton()}</div>` : '');
      case 'trace':
        return st.leads.filter((l) => l.trail.length).slice(0, 4).map((l) => `<div class="line" style="flex-wrap:wrap"><span>${esc(time(l.at))}</span>${trail(l.trail)}</div>`).join('')
          || '<p class="empty">No lead has come through a tracked link yet.</p>';
      case 'pipeline':
        return `<div class="line"><span>leads this week</span><span class="mono">${num(st.value.leadsWeek)}</span></div><div class="line"><span>CRM</span><span class="mono muted">not connected</span></div>`;
      case 'people':
        return `<div class="line"><span>suppressed</span><span class="mono">${num(st.people.suppressed)}</span></div><div class="line"><span>not confirmed</span><span class="mono">${num(st.people.unconfirmed)}</span></div><div class="line"><span>prospects written to</span><span class="mono">${num(st.people.prospectsContacted)}</span></div>`;
      case 'trust':
        return st.trust.map((t) => `<div class="line"><span>${esc(channel(t.channel))}</span><span class="mono ${t.level === 'acts' ? 'gold' : 'muted'}">${esc(levelLabel(t))}</span></div>`).join('');
      case 'ledger':
        return `<div class="line"><span>refused in code this week</span><span class="mono">${num(st.ledger.refusedWeek)}</span></div><div class="line"><span>entries in all</span><span class="mono">${num(st.ledger.entries)}</span></div>`;
      case 'system':
        return `<div class="line"><span>spent</span><span class="mono gold">${usd(st.fuel.spentUsd)} of ${usd(st.fuel.allowanceUsd)}</span></div><div class="line"><span>runs this month</span><span class="mono">${num(st.fuel.runs)}</span></div><div class="line"><span>sends</span><span class="mono">${st.workspace.sendState === 'frozen' ? '* frozen' : 'live'}</span></div>`;
      default: return '';
    }
  }

  function renderField() {
    const t = tiles();
    const row = (ids, name) => `<div class="row row--${name}" data-row="${name}">${ids.map((id) => {
      const x = t[id], stale = S.failedAt ? `<span class="asof">as of ${esc(hhmm(new Date(S.state.asOf)))} · <button class="btn" type="button" data-act="retry" style="min-height:28px;padding:0 10px">Retry</button></span>` : '';
      return `<article class="tile${x.uncertain ? ' tile--uncertain' : ''}" tabindex="0" data-id="${id}" aria-label="${esc(x.label)}: ${esc(x.metric)} ${esc(x.cap)}" aria-expanded="false">
        <div class="peek"><span class="label">${esc(x.label)}</span>
          <div><span class="metric">${x.uncertain ? '? ' : ''}${esc(x.metric)}</span><span class="cap" style="display:block">${esc(x.cap)}</span>
          ${x.sub ? `<span class="cap ${x.subClass || ''}" style="display:block;margin-top:10px">${esc(x.sub)}</span>` : ''}${stale}</div></div>
        <div class="detail" inert>${detail(id)}<a class="cap" href="#/${id}" data-open="${id}" style="margin-top:auto">Open ${esc(x.label.split(' ')[0])} <kbd>Enter</kbd></a></div>
      </article>`;
    }).join('')}</div>`;
    $('stage').innerHTML = `<div class="field" id="field" aria-label="BusinessDrive tile field">${row(PRIMARY, 'primary')}${row(TILE_IDS.filter((x) => !PRIMARY.includes(x)), 'secondary')}</div>`;
    sync();
  }

  function openId(row) { return S.hover[row] ?? S.pinned[row]; }

  function sync() {
    document.querySelectorAll('.row').forEach((el) => {
      const open = openId(el.dataset.row);
      el.toggleAttribute('data-has-open', !!open);
      el.querySelectorAll('.tile').forEach((tile) => {
        const on = tile.dataset.id === open;
        tile.toggleAttribute('data-open', on);
        tile.setAttribute('aria-expanded', String(on));
        tile.querySelector('.detail').inert = !on;
      });
    });
  }

  // ---- shared components

  function status(state) {
    const glyph = { running: '●', waiting: '', held: '? ', idle: '' }[state] || '';
    const word = state;
    return `<span class="status status--${esc(state)}">${glyph}${esc(word)}</span>`;
  }

  function levelLabel(t) {
    if (t.level === 'acts') return '★ on its own';
    if (t.level === 'locked') return 'always asks';
    return t.streak + ' of ' + t.needed;
  }

  function ladder(streak, level, vertical) {
    const cls = 'ladder' + (level === 'locked' ? ' ladder--locked' : '') + (vertical ? ' ladder--v' : '');
    const rungs = Array.from({ length: 10 }, (_, k) => `<span class="${level === 'locked' ? '' : k < streak ? 'on' : k === streak ? 'next' : ''}"></span>`).join('');
    return `<span class="${cls}" aria-hidden="true">${rungs}</span>`;
  }

  function trail(parts) {
    return `<span style="display:flex;gap:6px;flex-wrap:wrap">${parts.filter(Boolean).map((p, i, all) =>
      i === all.length - 1 && /^https:\/\//.test(p) ? `<a class="chip chip--root" href="${esc(p)}" rel="noopener noreferrer" target="_blank">${esc(p.replace(/^https:\/\//, ''))}</a>` : `<span class="chip">${esc(p)}</span>`).join('<span class="muted" aria-hidden="true">←</span>')}</span>`;
  }

  function kindLabel(d) {
    if (d.kind === 'post') return (d.draft ? channel(d.draft.channel) : 'Post') + ' post';
    if (d.kind === 'newsletter') return 'Newsletter';
    if (d.kind === 'outreach') return 'First email';
    return 'Question';
  }

  function paper(d, small) {
    const dr = d.draft;
    if (!dr) return `<div class="paper${small ? ' paper--small' : ''}"><p class="paper__text">${esc(d.question)}</p><div class="paper__meta">the draft was not recorded for this question; this is the run's own question</div></div>`;
    const where = d.kind === 'post' ? channel(dr.channel) : dr.to;
    return `<div class="paper${small ? ' paper--small' : ''}">
      <div class="paper__head"><b>${esc(where)}</b><span>${d.kind === 'post' ? 'goes out when approved' : 'sends when approved'}</span></div>
      <p class="paper__text">${esc(dr.text)}</p>
      ${small ? '' : `<div class="paper__meta">${num(dr.chars)} characters${dr.link ? ' · tracked link ' + esc(dr.link) : ''} · run ${esc(d.runId)}</div>`}
    </div>`;
  }

  function answerButtons(d, large) {
    const frozen = S.state.workspace.sendState === 'frozen';
    const why = !d.canAnswer ? 'Only a ' + d.role.replace('_', ' ') + ' can answer this.' : frozen ? 'Sends are stopped. This stays waiting until an admin resumes them.' : '';
    const label = d.kind === 'outreach' ? 'Send this one' : 'Approve';
    return `<button class="btn btn--value${large ? ' btn--lg' : ''}" type="button" data-act="approve" data-run="${esc(d.runId)}" data-step="${esc(d.stepId)}" ${why ? 'disabled' : ''}>${label}</button>
      <button class="btn btn--danger${large ? ' btn--lg' : ''}" type="button" data-act="decline" data-run="${esc(d.runId)}" data-step="${esc(d.stepId)}" ${d.canAnswer ? '' : 'disabled'}>Decline</button>
      ${why ? `<span class="cap" style="align-self:center">${esc(why)}</span>` : ''}`;
  }

  function stopButton() {
    const frozen = S.state.workspace.sendState === 'frozen';
    return `<button class="btn btn--danger stop" type="button" data-act="${frozen ? 'resume' : 'freeze'}" aria-pressed="${frozen}">${frozen ? '▶ Resume sends…' : '■ Stop all sends'}</button>`;
  }

  function rail(active) {
    const t = tiles();
    return `<nav class="rail" aria-label="Other tiles">${TILE_IDS.filter((id) => id !== active).map((id) =>
      `<a class="rt" href="#/${id}"><span style="display:flex;flex-direction:column;gap:2px;min-width:0"><span class="label" style="font-size:10.5px">${esc(t[id].label.split(' ')[0])}</span><span class="rt__n">${esc(t[id].metric)}</span></span><span class="hint">${esc(t[id].cap)}</span></a>`).join('')}</nav>`;
  }

  function shell(id, top, body) {
    return `<section class="view" aria-labelledby="view-title">
      <div class="view__top"><a class="back" href="#/">← Field <kbd>Esc</kbd></a>${top || ''}</div>
      ${S.state.workspace.sendState === 'frozen' ? '<div class="frozenbar" role="status"><b>All sends are stopped.</b> Agents keep reading, writing and checking; nothing is posted or emailed. Approvals wait until an admin resumes sends.</div>' : ''}
      ${body}${rail(id)}</section>`;
  }

  // ---- opened views

  const VIEWS = {
    decide() {
      const list = S.state.decide;
      if (!list.length) return shell('decide', '', `<h1 class="title" id="view-title">Nothing is waiting on you.</h1><p class="cap">When a channel hasn't earned the right to post on its own, or for every email, the exact text waits here for a person.</p>`);
      S.pick = Math.min(S.pick, list.length - 1);
      const d = list[S.pick], dr = d.draft;
      const queue = list.map((x, i) => `<button type="button" class="qitem" data-act="pick" data-i="${i}" aria-current="${i === S.pick}">
          <span class="qitem__k"><span>${esc(kindLabel(x))}</span><span>${x.canAnswer ? '' : 'for ' + esc(x.role.replace('_', ' '))}</span></span>
          <span style="font-size:14px;line-height:19px">${esc(x.draft ? x.draft.title : x.question.split('\n')[0])}</span>
          <span class="cap muted">no estimate yet</span></button>`).join('');
      const evidence = dr && dr.evidence ? `<span style="font-size:13.5px;line-height:19px;color:var(--bd-color-text-secondary)">“${esc(dr.evidence)}”</span>
          <span style="display:flex;gap:6px;flex-wrap:wrap">${dr.source ? `<a class="chip chip--root" href="${esc(dr.source)}" target="_blank" rel="noopener noreferrer">${esc(dr.source.replace(/^https:\/\//, ''))}</a>` : ''}<span class="chip">feature: ${esc(dr.feature)}</span></span>`
        : `<span class="cap">${d.kind === 'outreach' ? 'The organisation and its address were checked in code: a business address on the site it was found on.' : 'No feature evidence was recorded for this draft.'}</span>`;
      const policy = dr ? `<span class="ok">✓ Passed every policy (${esc(dr.policy.version)})${dr.policy.rewritten ? ' · rewritten once to pass' : ''}</span>` : '';
      const trust = dr ? `<div class="panel"><div style="display:flex;justify-content:space-between;align-items:baseline"><span class="label">Trust</span><span class="serif" style="font-size:22px">${esc(dr.trust.label)}</span></div>
          ${ladder(dr.trust.streak, dr.trust.label === 'always asks' ? 'locked' : 'asks')}<span class="cap muted">${esc(dr.trust.note)}</span></div>` : '';
      return shell('decide', `<span class="cap muted"><kbd>J</kbd> <kbd>K</kbd> move · <kbd>A</kbd> approve · <kbd>D</kbd> decline</span>`, `
        <div class="decide">
          <nav class="queue" aria-label="Decisions waiting"><div style="display:flex;align-items:baseline;gap:10px;padding:0 4px 6px"><span class="serif" style="font-size:64px;line-height:56px">${list.length}</span><span class="cap">waiting</span></div>${queue}</nav>
          <article style="display:flex;flex-direction:column;gap:14px;min-width:0">
            <span class="label">${esc(kindLabel(d))}${dr && dr.to && d.kind !== 'post' ? ' · ' + esc(dr.to) : ''}</span>
            <h1 class="title" id="view-title" style="font-size:40px;line-height:46px">${esc(dr ? dr.title : 'A run is waiting')}</h1>
            ${paper(d, false)}
            <span class="cap muted">The exact text that will go out. Nothing is summarised. To change it, decline it; the next run writes another.</span>
          </article>
          <aside style="display:flex;flex-direction:column;gap:12px">
            <div class="panel panel--value"><span class="label label--value">Expected value</span><span class="serif muted" style="font-size:28px">no estimate yet</span><span class="cap">BusinessDrive shows an estimate only when enough similar posts have results to base it on.</span></div>
            <div class="panel"><span class="label">Why we can say it</span>${evidence}${policy}</div>
            ${trust}
            <div style="display:flex;gap:8px;flex-wrap:wrap">${answerButtons(d, true)}</div>
          </aside>
        </div>`);
    },

    agents() {
      const st = S.state, running = st.agents.filter((a) => a.state === 'running').length;
      const cards = st.agents.map((a) => `<section class="acard${a.state === 'running' ? ' acard--running' : ''}">
          <div style="display:flex;justify-content:space-between;align-items:center;gap:8px"><span class="mono agent">${esc(a.name)}</span>${status(a.state)}</div>
          <span class="cap" style="min-height:34px">${esc(a.role)}</span>
          <span style="font-size:14px">${esc(a.headline)}</span>
          <span class="line" style="margin-top:auto"><span class="muted">Fuel this month</span><span class="mono ${S.state.fuel.priced ? 'gold' : 'muted'}">${fuelText(a.fuelUsd)}</span></span>
        </section>`).join('');
      const trust = st.trust.map((t) => `<div style="display:flex;flex-direction:column;gap:8px">${ladder(t.streak, t.level, true)}
          <span style="font-size:13px;font-weight:600">${esc(channel(t.channel))}</span><span class="serif ${t.level === 'acts' ? 'gold' : ''}" style="font-size:18px">${esc(levelLabel(t))}</span><span class="cap muted">${esc(t.note)}</span></div>`).join('');
      const log = st.activity.slice(0, 12).map((l) => `<div class="line" style="justify-content:flex-start;align-items:baseline"><span class="mono muted" style="width:120px;flex:none">${esc(time(l.at))}</span>
          <span class="mono ${l.uncertain ? 'unsure' : l.kind === 'refused' ? 'danger' : 'agent'}" style="width:130px;flex:none">${l.uncertain ? '? ' : ''}${esc(l.kind.replace('_', ' '))}</span><span style="overflow-wrap:anywhere">${esc(l.channel)} · ${esc(l.receipt)}</span></div>`).join('')
        || '<p class="empty">Nothing has been sent or refused yet.</p>';
      return shell('agents', has('admin') ? stopButton() : '', `
        <h1 class="title--xl serif" id="view-title">Five agents. <i class="agent">${running ? running + (running === 1 ? ' is' : ' are') + ' working now.' : 'All idle.'}</i></h1>
        <div class="agents">${cards}</div>
        <div class="grid" style="grid-template-columns:minmax(0,1.2fr) minmax(0,1fr)">
          <section class="panel"><div style="display:flex;justify-content:space-between;gap:12px;flex-wrap:wrap"><h2 class="label">Trust, earned per channel</h2><span class="cap muted">10 approvals in a row · one decline resets</span></div><div class="trustgrid">${trust}</div></section>
          <section class="panel"><h2 class="label">Activity, with receipts</h2>${log}<a class="cap" href="#/ledger">Full ledger</a></section>
        </div>`);
    },

    value() {
      const v = S.state.value;
      const max = Math.max(1, ...v.chain.map((c) => Number(c.value) || 0));
      const chain = v.chain.map((c) => `<li><span class="serif" style="font-size:30px;line-height:30px">${num(c.value)}</span><span class="cap">${esc(c.label)}</span>
          <span class="col" style="height:${Math.max(6, Math.round((Number(c.value) || 0) / max * 90))}px" aria-hidden="true"></span></li>`).join('');
      const maxLeads = Math.max(1, ...v.byChannel.map((c) => c.leads));
      const channels = v.byChannel.map((c) => `<div style="display:grid;grid-template-columns:110px 1fr 120px;gap:12px;align-items:center;padding:6px 0;font-size:13px">
          <span>${esc(channel(c.channel))}</span><span class="bar"><span style="width:${Math.max(3, Math.round(c.leads / maxLeads * 100))}%"></span></span><span class="mono" style="text-align:right">${num(c.leads)} leads · ${num(c.clicks)} clicks</span></div>`).join('')
        || '<p class="empty">No posts or emails have gone out this month yet.</p>';
      return shell('value', '', `
        <section style="display:flex;flex-wrap:wrap;align-items:flex-end;gap:16px 56px">
          <div style="display:flex;flex-direction:column;gap:6px"><span class="label label--value">Value · ${esc(S.state.workspace.name)}</span>
            <h1 class="hero serif" id="view-title">${num(v.leadsMonth)}</h1><span class="cap" style="font-size:16px">leads in ${esc(monthName(S.state.fuel.month))}, on <span class="gold">${fuelText(v.spentUsd)}</span> fuel${S.state.fuel.priced ? '' : ' (these models have no price, so spend is counted in tokens)'}</span></div>
          <div style="display:grid;grid-template-columns:repeat(3,auto);gap:4px 40px;padding-bottom:10px">
            <span class="serif gold" style="font-size:44px;line-height:44px">${v.costPerLeadUsd != null ? usd(v.costPerLeadUsd) : '—'}</span><span class="serif" style="font-size:44px;line-height:44px">${num(v.clicksMonth)}</span><span class="serif" style="font-size:44px;line-height:44px">${num(v.leadsWeek)}</span>
            <span class="cap muted">per lead</span><span class="cap muted">clicks</span><span class="cap muted">leads this week</span></div>
        </section>
        <section class="panel"><h2 class="label">How the month turned into leads</h2><ol class="chain">${chain}</ol></section>
        <div class="grid" style="grid-template-columns:minmax(0,1fr) minmax(0,1fr)">
          <section class="panel"><h2 class="label">Where the leads came from</h2>${channels}<span class="cap muted">Attributed to ${esc(v.attribution)}.</span></section>
          <section class="panel"><h2 class="label">Pipeline and revenue</h2><p class="empty">Deals, meetings and revenue need a CRM, and none is connected. BusinessDrive does not estimate them.</p></section>
        </div>`);
    },

    trace() {
      const st = S.state;
      const leads = st.leads.map((l) => `<tr><td>${esc(time(l.at))}</td><td>${esc(l.source || '—')}</td><td>${l.trail.length ? trail(l.trail) : '<span class="muted">no tracked link</span>'}</td></tr>`).join('');
      const features = st.features.map((f) => `<tr><td><b>${esc(f.name)}</b><br><span class="cap">${esc(f.benefit)}</span></td><td>“${esc(f.evidence)}”</td><td><a class="chip chip--root" href="${esc(f.source)}" target="_blank" rel="noopener noreferrer">${esc(f.source.replace(/^https:\/\//, ''))}</a></td><td class="mono">${f.announced ? num(f.announced) + '×' : 'not yet'}</td></tr>`).join('');
      return shell('trace', '', `<h1 class="title" id="view-title">From a lead back to its proof</h1>
        <section class="panel"><h2 class="label">Leads and their trail</h2>${leads ? `<div class="scroll"><table><thead><tr><th>When</th><th>Where it came in</th><th>Trail: link ← feature ← source</th></tr></thead><tbody>${leads}</tbody></table></div>` : '<p class="empty">No leads yet this month.</p>'}</section>
        <section class="panel"><h2 class="label">Features, with the words that prove them</h2>${features ? `<div class="scroll"><table><thead><tr><th>Feature</th><th>Evidence, as the source states it</th><th>Source</th><th>Announced</th></tr></thead><tbody>${features}</tbody></table></div>` : '<p class="empty">No campaign has read the sources yet.</p>'}</section>`);
    },

    pipeline() {
      const st = S.state;
      const runs = st.runs.map((r) => `<tr><td class="mono">${esc(r.runId)}</td><td>${esc(r.workflow)}</td><td>${status(r.status === 'suspended' ? 'waiting' : r.status === 'running' ? 'running' : r.status)}</td><td>${esc(time(r.updated))}</td><td class="cap">${esc(r.detail)}</td></tr>`).join('');
      return shell('pipeline', has('marketer') || has('admin') ? `<span style="display:flex;gap:8px;flex-wrap:wrap">${['Campaign', 'Prospects', 'WeeklyReport'].map((w) => `<button class="btn" type="button" data-act="run" data-workflow="${w}">Run ${w === 'WeeklyReport' ? 'report' : w.toLowerCase()} now</button>`).join('')}</span>` : '', `
        <h1 class="title" id="view-title">${num(st.value.leadsMonth)} leads · ${num(st.value.clicksMonth)} clicks this month</h1>
        <p class="empty">Meetings, deals and pipeline need a CRM; none is connected. Leads arrive through the lead webhook with the code of the link that brought them.</p>
        <section class="panel"><h2 class="label">Runs</h2>${runs ? `<div class="scroll"><table><thead><tr><th>Run</th><th>Workflow</th><th>State</th><th>Updated</th><th>Detail</th></tr></thead><tbody>${runs}</tbody></table></div>` : '<p class="empty">No runs yet.</p>'}</section>`);
    },

    people() {
      const p = S.state.people;
      const row = (a, b) => `<div class="line"><span>${esc(b)}</span><span class="serif" style="font-size:28px">${num(a)}</span></div>`;
      return shell('people', '', `<h1 class="title" id="view-title">${num(p.optedIn)} people opted in</h1>
        <div class="grid" style="grid-template-columns:minmax(0,1fr) minmax(0,1fr)">
          <section class="panel"><h2 class="label">Newsletter audience</h2>${row(p.optedIn, 'confirmed (double opt-in), not suppressed')}${row(p.unconfirmed, 'not confirmed: never emailed')}${row(p.suppressed, 'suppressed: unsubscribed, bounced or erased')}</section>
          <section class="panel"><h2 class="label">Prospects</h2>${row(p.prospectsContacted, 'written to once, in all')}${row(p.prospectsThisWeek, 'this week (at most 10)')}<span class="cap muted">Each first email is approved one at a time. Nobody is written to twice.</span></section>
        </div>`);
    },

    trust() {
      const st = S.state;
      const cards = st.trust.map((t) => `<section class="panel"><div style="display:flex;justify-content:space-between;align-items:baseline"><h2 style="font-size:15px">${esc(channel(t.channel))}</h2><span class="serif ${t.level === 'acts' ? 'gold' : ''}" style="font-size:22px">${esc(levelLabel(t))}</span></div>
          ${ladder(t.streak, t.level, false)}<span class="cap muted">${esc(t.note)}${t.declines ? ' · ' + num(t.declines) + ' declined in all' : ''}</span></section>`).join('');
      return shell('trust', '', `<h1 class="title" id="view-title">Trust is earned, not toggled</h1>
        <p class="cap">Every channel asks a person until 10 approvals in a row; then it may post on its own, up to the ceiling an admin sets, with 1 post in 10 still checked. One decline sends it back to zero. Email always asks.</p>
        <div class="grid" style="grid-template-columns:repeat(auto-fit,minmax(260px,1fr))">${cards}</div>
        <section class="panel"><h2 class="label">Policies</h2><span>Every text passes the brand, claims and conduct policies before it can reach a person or a channel. An unsure answer blocks like a violation.</span><span class="mono muted">fingerprint ${esc(st.settings.policies)}</span></section>`);
    },

    ledger() {
      if (!S.audit) { loadAudit(); return shell('ledger', '', '<h1 class="title" id="view-title">Ledger</h1><p class="cap">Loading every send…</p>'); }
      const rows = S.audit.slice().reverse().map((e) => {
        const uncertain = /[1-9][0-9]* may not have been sent/.test(e.receipt || '');
        return `<tr><td>${esc(time(e.at))}</td><td class="mono ${uncertain ? 'unsure' : e.kind === 'REFUSED' ? 'danger' : ''}">${uncertain ? '? ' : ''}${esc(e.kind.toLowerCase().replace('_', ' '))}</td><td>${esc(e.channel)}</td><td>${esc(e.decidedBy)}</td>
          <td>${esc(e.receipt)}${e.text ? `<details><summary>exact text</summary><pre>${esc(e.text)}</pre></details>` : ''}</td><td class="mono muted">${esc((e.policies || '').replace('sha256:', ''))}</td></tr>`;
      }).join('');
      return shell('ledger', '', `<h1 class="title" id="view-title">Every send, with its receipt</h1>
        <section class="panel">${rows ? `<div class="scroll"><table><thead><tr><th>When</th><th>What</th><th>Where</th><th>Decided by</th><th>Receipt and text</th><th>Policies</th></tr></thead><tbody>${rows}</tbody></table></div>` : '<p class="empty">Nothing has been sent, declined or refused yet.</p>'}</section>`);
    },

    system() {
      const st = S.state, s = st.settings, f = st.fuel;
      const channels = s.channels.map((c) => `<div class="line"><span>${esc(channel(c.channel))}</span><span class="mono">${c.connected ? '<span class="ok">✓ connected</span>' : '<span class="warn">‖ not connected</span>'} · ceiling ${esc(c.ceiling)}</span></div>`).join('');
      const people = s.people.map((p) => `<div class="line"><span>${esc(p.name)} <span class="muted">${esc(p.email)}</span></span><span class="mono">${esc(p.roles.join(', '))}</span></div>`).join('');
      const sources = s.sources.map((x) => `<div class="line"><span>${esc(x.kind)}</span><span class="mono" style="overflow-wrap:anywhere">${esc(x.location)}</span></div>`).join('');
      return shell('system', has('admin') ? stopButton() : '', `<h1 class="title" id="view-title">${esc(st.workspace.name)}</h1>
        <div class="grid" style="grid-template-columns:repeat(auto-fit,minmax(300px,1fr))">
          <section class="panel panel--value"><h2 class="label label--value">Fuel · ${esc(monthName(f.month))}</h2><span class="serif ${f.priced ? 'gold' : 'muted'}" style="font-size:44px;line-height:44px">${fuelText(f.spentUsd)}</span><span class="cap">of ${usd(f.allowanceUsd)} · the owner is warned at ${num(f.alertPct)}% · a run starts only with ${usd(f.reserveUsd)} left</span>
            <span class="bar"><span style="width:${Math.max(1, f.pct)}%"></span></span><span class="cap muted">${num(f.tokens)} tokens in ${num(f.runs)} runs</span></section>
          <section class="panel"><h2 class="label">Channels</h2>${channels}<div class="line"><span>Email</span><span class="mono">${s.email ? '<span class="ok">✓ connected</span>' : '<span class="warn">‖ not connected</span>'}</span></div></section>
          <section class="panel"><h2 class="label">Sources</h2>${sources}</section>
          <section class="panel"><h2 class="label">People and roles</h2>${people}</section>
          <section class="panel"><h2 class="label">Where things go</h2><div class="line"><span>Product</span><span class="mono">${esc(s.productUrl)}</span></div><div class="line"><span>Owner's reports</span><span class="mono">${esc(s.owner)}</span></div><div class="line"><span>Sender</span><span class="mono">${esc(s.sender)}</span></div><div class="line"><span>Lead webhook</span><span class="mono">${s.leadWebhook ? 'on' : 'off'}</span></div></section>
        </div>
        <p class="cap muted">These settings live in the workspace file, so a change is reviewed like code. The console shows them; it does not edit them.</p>`);
    },
  };

  async function loadAudit() {
    try {
      S.audit = await api('/api/workspaces/' + encodeURIComponent(S.ws) + '/audit');
      if (route() === 'ledger') render();
    } catch (e) {
      toast(e.message);
    }
  }

  // ---- routing and rendering

  function route() {
    const r = location.hash.replace(/^#\/?/, '');
    return TILE_IDS.includes(r) ? r : '';
  }

  function render() {
    if (!S.state) return;
    renderSpine();
    const r = route();
    if (!r) return renderField();
    $('stage').innerHTML = VIEWS[r]();
    const h = $('view-title');
    if (h && document.activeElement === document.body) h.setAttribute('tabindex', '-1');
  }

  // ---- actions

  async function act(el) {
    const a = el.dataset.act;
    S.fastUntil = Date.now() + FAST_FOR_MS; // a run carries on in the background: look again soon
    try {
      if (a === 'retry') return load();
      if (a === 'theme') { const root = document.documentElement, light = root.dataset.theme !== 'light'; root.dataset.theme = light ? 'light' : 'dark'; write('bd.theme', root.dataset.theme); return; }
      if (a === 'signout') return signOut('');
      if (a === 'workspace') {
        if (S.workspaces.length < 2) return toast('You work on one workspace: ' + S.state.workspace.name + '.');
        const i = S.workspaces.findIndex((w) => w.id === S.ws);
        S.ws = S.workspaces[(i + 1) % S.workspaces.length].id; S.audit = null; S.pick = 0;
        return load();
      }
      if (a === 'pick') { S.pick = Number(el.dataset.i); return render(); }
      if (a === 'approve' || a === 'decline') {
        el.disabled = true;
        await api('/api/workspaces/' + encodeURIComponent(S.ws) + '/approvals', { runId: el.dataset.run, stepId: el.dataset.step, decision: a });
        toast(a === 'approve' ? 'Approved. The run carries on; its receipt goes in the Ledger.' : 'Declined. Nothing was sent, and the channel starts again from zero.');
        S.audit = null;
        return load();
      }
      if (a === 'freeze') {
        await api('/api/workspaces/' + encodeURIComponent(S.ws) + '/freeze', { on: true });
        toast('All sends stopped. Agents keep drafting; approvals wait.');
        return load();
      }
      if (a === 'resume') return askReason();
      if (a === 'run') {
        const r = await api('/api/workspaces/' + encodeURIComponent(S.ws) + '/runs', { workflow: el.dataset.workflow });
        toast('Started ' + r.runId + '.');
        return load();
      }
    } catch (e) {
      el.disabled = false;
      toast(e.message);
    }
  }

  function askReason() {
    const d = $('dialog');
    d.innerHTML = `<form method="dialog" id="resume-form"><h2 class="title" style="font-size:28px">Resume sends?</h2>
      <p class="cap">Nothing that waited is sent by this: each item still needs its approval. Say why, for the Ledger.</p>
      <label class="label" for="reason">Reason</label><textarea id="reason" rows="3" required maxlength="500"></textarea>
      <div style="display:flex;gap:8px;justify-content:flex-end"><button class="btn" value="cancel" formnovalidate>Cancel</button><button class="btn btn--value" value="ok">Resume sends</button></div></form>`;
    d.showModal();
    $('resume-form').addEventListener('submit', async (e) => {
      if (e.submitter && e.submitter.value === 'cancel') return;
      e.preventDefault();
      try {
        await api('/api/workspaces/' + encodeURIComponent(S.ws) + '/freeze', { on: false, reason: $('reason').value });
        d.close();
        toast('Sends resumed. Waiting items still need their approval.');
        load();
      } catch (err) {
        toast(err.message);
      }
    });
  }

  let toastTimer;
  function toast(message) {
    const el = $('toast');
    el.textContent = message;
    el.setAttribute('data-show', '');
    clearTimeout(toastTimer);
    toastTimer = setTimeout(() => el.removeAttribute('data-show'), 3200);
  }

  // ---- events

  document.addEventListener('click', (e) => {
    const btn = e.target.closest('[data-act]');
    if (btn) { e.preventDefault(); e.stopPropagation(); return act(btn); }
    const opener = e.target.closest('[data-open]');
    if (opener) return;
    const tile = e.target.closest('.tile');
    if (!tile) return;
    S.pinned[tile.parentElement.dataset.row] = tile.dataset.id;
    sync();
  });

  document.addEventListener('pointerover', (e) => {
    if (e.pointerType === 'touch') return;
    const tile = e.target.closest('.tile');
    if (!tile) return;
    const row = tile.parentElement.dataset.row;
    if (S.hover[row] !== tile.dataset.id) { S.hover[row] = tile.dataset.id; sync(); }
  });

  document.addEventListener('pointerout', (e) => {
    const row = e.target.closest && e.target.closest('.row');
    if (row && !row.contains(e.relatedTarget)) { S.hover[row.dataset.row] = null; sync(); }
  });

  document.addEventListener('focusin', (e) => {
    const tile = e.target.closest && e.target.closest('.tile');
    if (tile) { S.hover[tile.parentElement.dataset.row] = tile.dataset.id; sync(); }
  });

  document.addEventListener('keydown', (e) => {
    if (e.target.matches && e.target.matches('input, textarea')) return;
    const r = route();
    if (e.key === 'Escape' && r) { location.hash = '#/'; return; }
    if (r === 'decide' && S.state && S.state.decide.length) {
      const k = e.key.toLowerCase();
      if (k === 'j' || k === 'k') { S.pick = (S.pick + (k === 'j' ? 1 : -1) + S.state.decide.length) % S.state.decide.length; render(); return; }
      if (k === 'a' || k === 'd') { const b = document.querySelector(`[data-act="${k === 'a' ? 'approve' : 'decline'}"]`); if (b && !b.disabled) act(b); return; }
    }
    const tile = e.target.closest && e.target.closest('.tile');
    if (!tile || e.target !== tile) return;
    const all = [...document.querySelectorAll('.tile')], i = all.indexOf(tile), row = tile.parentElement.dataset.row;
    if (e.key === 'ArrowRight' || e.key === 'ArrowLeft') { e.preventDefault(); all[(i + (e.key === 'ArrowRight' ? 1 : -1) + all.length) % all.length].focus(); }
    if (e.key === 'ArrowDown' || e.key === 'ArrowUp') { e.preventDefault(); const other = document.querySelector(`[data-row="${row === 'primary' ? 'secondary' : 'primary'}"] .tile`); if (other) other.focus(); }
    if (e.key === 'Enter' || e.key === ' ') {
      e.preventDefault();
      if (S.pinned[row] === tile.dataset.id) { location.hash = '#/' + tile.dataset.id; return; }
      S.pinned[row] = tile.dataset.id; sync();
    }
    if (e.key === 'Escape') { S.pinned[row] = row === 'primary' ? 'value' : null; S.hover[row] = null; sync(); }
  });

  window.addEventListener('hashchange', () => { if (route() === 'ledger') S.audit = null; render(); window.scrollTo(0, 0); });

  // ---- start

  const theme = read('bd.theme');
  if (theme) document.documentElement.dataset.theme = theme;
  if (!S.token) {
    renderSignIn('');
  } else {
    api('/api/workspaces').then((ws) => { S.workspaces = ws; S.ws = ws[0].id; return load(); }).catch(() => signOut('Sign in again.'));
  }
  setInterval(() => {
    if (!S.token || !S.ws || document.visibilityState !== 'visible') return;
    const now = Date.now();
    if (now < S.fastUntil || now - S.lastPoll >= POLL_MS) { S.lastPoll = now; load(true); }
  }, FAST_MS);
})();

// Reads stats.json (written by the Minecraft plugin) and fills the page. Text is only ever set with textContent,
// never as HTML, so nothing in the data can run in the visitor's browser.
'use strict';

const $ = (id) => document.getElementById(id);
const number = new Intl.NumberFormat('fr-FR');
const dateTime = new Intl.DateTimeFormat('fr-FR', { dateStyle: 'full', timeStyle: 'short', timeZone: 'Europe/Paris' });
const COLOR = /^#[0-9a-fA-F]{3,8}$/;

function el(tag, className, text) {
  const node = document.createElement(tag);
  if (className) node.className = className;
  if (text !== undefined) node.textContent = text;
  return node;
}

function bars(list, rows, valueKey, extra) {
  const max = Math.max(1, ...rows.map((r) => Number(r[valueKey]) || 0));
  list.replaceChildren(...rows.map((r, i) => {
    const value = Number(r[valueKey]) || 0;
    const li = el('li');
    const track = el('span', 'track');
    const fill = el('span', 'fill');
    fill.style.width = (100 * value / max).toFixed(1) + '%';
    fill.style.background = COLOR.test(r.color) ? r.color : '#888';
    track.append(fill);
    const val = el('span', 'value', number.format(value));
    if (extra) {
      const more = extra(r);
      if (more) val.append(el('small', null, ' ' + more));
    }
    li.append(el('span', 'rank', String(i + 1)), el('span', 'name', String(r.name)), track, val);
    return li;
  }));
}

function render(data) {
  $('season').textContent = 'Saison ' + String(data.season).replace(/^saison-?/i, '');
  $('updated').textContent = 'mis à jour ' + dateTime.format(new Date(data.generatedAt));
  bars($('ranking'), data.ranking || [], 'points',
    (r) => (r.members ? '· ' + r.members + (r.members > 1 ? ' joueurs' : ' joueur') : ''));

  const ev = data.event;
  $('event-section').hidden = !ev;
  if (ev) {
    $('event-title').textContent = ev.title;
    $('event-goal').textContent = '(' + ev.goal + ')';
    $('event-end').textContent = dateTime.format(new Date(ev.end));
    bars($('event-standings'), ev.standings || [], 'amount');
  }

  const players = data.topPlayers;
  $('players-section').hidden = !Array.isArray(players) || players.length === 0;
  if (Array.isArray(players)) {
    $('players').replaceChildren(...players.map((p) => {
      const li = el('li');
      li.append(el('span', null, String(p.name)), el('span', 'value', number.format(Number(p.points) || 0)));
      return li;
    }));
  }
  $('error').hidden = true;
}

async function load() {
  try {
    const response = await fetch('stats.json', { cache: 'no-store' });
    if (!response.ok) throw new Error(String(response.status));
    render(await response.json());
  } catch (e) {
    $('error').hidden = false;
  }
}

load();
setInterval(load, 60000);

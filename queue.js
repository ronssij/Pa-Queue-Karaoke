import { randomUUID } from 'node:crypto';

export const MAX_WAITING = 20;
const HOSTS = new Set(['youtube.com', 'www.youtube.com', 'm.youtube.com', 'music.youtube.com']);

export function parseVideoId(input) {
  if (typeof input !== 'string') return null;
  // Share sheets often add text around the link.
  const link = input.match(/https?:\/\/\S+/i)?.[0] ?? `https://${input.trim()}`;
  if (!URL.canParse(link)) return null;
  const url = new URL(link);
  const parts = url.pathname.split('/');
  let id;
  if (url.hostname === 'youtu.be') id = parts[1];
  else if (HOSTS.has(url.hostname)) {
    id = ['shorts', 'embed', 'live'].includes(parts[1]) ? parts[2] : url.searchParams.get('v');
  }
  return /^[\w-]{11}$/.test(id ?? '') ? id : null;
}

export const newState = () => ({ current: null, queue: [], turn: 0, lastTurn: {}, tvTokens: [], reserved: 0 });

// Name is part of the key so people sharing a phone still take turns.
const singer = (song) => `${song.owner}\n${song.name.toLowerCase()}`;

// Songs the host placed come first, in that order. After them, whoever sang longest ago
// goes next, and ties go to the song added first.
export function upcoming(state) {
  const last = { ...state.lastTurn };
  let turn = state.turn;
  const order = state.queue.filter((song) => song.placed);
  const rest = state.queue.filter((song) => !song.placed);
  for (const song of order) last[singer(song)] = ++turn;
  while (rest.length) {
    let next = 0;
    rest.forEach((song, i) => {
      if ((last[singer(song)] ?? 0) < (last[singer(rest[next])] ?? 0)) next = i;
    });
    const [song] = rest.splice(next, 1);
    last[singer(song)] = ++turn;
    order.push(song);
  }
  return order;
}

function playNext(state) {
  state.current = upcoming(state)[0] ?? null;
  if (!state.current) return;
  state.queue = state.queue.filter((song) => song !== state.current);
  state.lastTurn[singer(state.current)] = ++state.turn;
}

export function addSong(state, { videoId, title, name, owner }) {
  if (state.queue.filter((song) => song.owner === owner).length >= MAX_WAITING) return null;
  const song = { id: randomUUID(), no: ++state.reserved, videoId, title, name, owner };
  state.queue.push(song);
  if (!state.current) playNext(state);
  return song;
}

export function removeSong(state, id, owner) {
  const i = state.queue.findIndex((song) => song.id === id && song.owner === owner);
  if (i < 0) return false;
  state.queue.splice(i, 1);
  return true;
}

// Fixes the order from the top down to the moved song. Songs below keep taking turns,
// so one move does not send every later guest to the back.
export function moveSong(state, id, by) {
  const order = upcoming(state);
  const from = order.findIndex((song) => song.id === id);
  if (from < 0) return false;
  const to = Math.min(Math.max(from + by, 0), order.length - 1);
  if (to === from) return true;
  order.splice(to, 0, ...order.splice(from, 1));
  for (const song of order.slice(0, Math.max(from, to) + 1)) song.placed = true;
  state.queue = order;
  return true;
}

// The ID guards against a late or repeated report skipping the following song.
export function advance(state, id) {
  if (!state.current || state.current.id !== id) return false;
  playNext(state);
  return true;
}

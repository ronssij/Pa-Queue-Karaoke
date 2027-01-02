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

// The queue plays from the top: first come, first served, unless the host moves a song.
export const newState = () => ({ current: null, queue: [], tvTokens: [], reserved: 0 });

function playNext(state) {
  state.current = state.queue.shift() ?? null;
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

export function moveSong(state, id, by) {
  const from = state.queue.findIndex((song) => song.id === id);
  if (from < 0) return false;
  const to = Math.min(Math.max(from + by, 0), state.queue.length - 1);
  state.queue.splice(to, 0, ...state.queue.splice(from, 1));
  return true;
}

// The ID guards against a late or repeated report skipping the following song.
export function advance(state, id) {
  if (!state.current || state.current.id !== id) return false;
  playNext(state);
  return true;
}

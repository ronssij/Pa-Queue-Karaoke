// The song lines in the menu bar or tray menu.
const SHOWN = 10;
const WIDTH = 60;

// A single & in a menu marks a shortcut key and is not shown.
const line = (text) => (text.length > WIDTH ? `${text.slice(0, WIDTH - 1)}…` : text).replaceAll('&', '&&');
const nameAndTitle = (song) => `${song.name}, ${song.title}`;

export function songLines({ current, queue }) {
  const next = queue.slice(0, SHOWN).map((song) => line(`${String(song.no ?? 0).padStart(2, '0')}  ${nameAndTitle(song)}`));
  if (queue.length > SHOWN) next.push(`and ${queue.length - SHOWN} more`);
  return {
    now: current ? line(`Now singing: ${nameAndTitle(current)}`) : 'The mic is free',
    next: next.length ? next : ['No songs reserved'],
  };
}

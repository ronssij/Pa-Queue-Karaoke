// Shared by every page: small drawing helpers for the videoke look.
const $ = (id) => document.getElementById(id);
function el(tag, className = '', text = '') {
  const e = document.createElement(tag);
  e.className = className;
  e.textContent = text;
  return e;
}

// Seven bars per digit, drawn here so no display font is needed.
const BARS = ['2,0 10,0 8.5,2.4 3.5,2.4', '11,1 11,9 8.8,7.8 8.8,3', '11,11 11,19 8.8,17 8.8,12.2', '2,20 10,20 8.5,17.6 3.5,17.6',
  '1,11 1,19 3.2,17 3.2,12.2', '1,1 1,9 3.2,7.8 3.2,3', '2.2,10 3.6,8.8 8.4,8.8 9.8,10 8.4,11.2 3.6,11.2'];
const LIT = ['012345', '12', '01346', '01236', '1256', '02356', '023456', '012', '0123456', '012356'];
function led(digits, target = el('span')) {
  target.classList.add('led');
  target.setAttribute('role', 'img');
  target.setAttribute('aria-label', digits);
  target.innerHTML = [...digits].map((digit) => `<svg viewBox="-1 0 14 20" aria-hidden="true">${
    BARS.map((points, i) => `<polygon points="${points}" class="${LIT[digit]?.includes(i) ? 'on' : 'off'}"/>`).join('')}</svg>`).join('');
  return target;
}
const songNumber = (song, target) => led(String(song?.no ?? 0).padStart(2, '0'), target);

function lyric(text, target = el('div', 'lyric')) {
  if (!target.firstElementChild) target.append(el('span'));
  target.dataset.text = text;
  target.firstElementChild.textContent = text;
  return target;
}

function nameAndTitle(song) {
  const text = el('div');
  text.append(el('strong', '', song.name), el('p', 'clip', song.title));
  return text;
}

for (const strip of document.querySelectorAll('.bulbs')) {
  for (let n = 0; n < (strip.dataset.count ?? 16); n++) {
    const bulb = el('i');
    bulb.style.setProperty('--c', ['#ff3b2f', '#ffe500', '#17c653', '#27c4ff'][n % 4]);
    bulb.style.setProperty('--n', n % 4);
    strip.append(bulb);
  }
}
document.querySelector('.splash')?.addEventListener('pointerdown', (event) => event.currentTarget.remove());

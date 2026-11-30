const page = document.querySelector('#page');
const status = document.querySelector('#status');
const prev = document.querySelector('#prev');
const next = document.querySelector('#next');
document.documentElement.dataset.appearance = new URLSearchParams(location.search).get('appearance');
let index = 0, count = 0, generation = 0, timer;
async function show(number) {
  const request = ++generation;
  if (index !== number) page.hidden = true;
  index = number;
  prev.disabled = index === 0;
  next.disabled = index + 1 >= count;
  status.textContent = (index + 1) + ' / ' + count;
  const width = Math.min(2400, Math.ceil(innerWidth * devicePixelRatio * (visualViewport?.scale || 1)));
  const draft = new Image();
  draft.src = '/pdf-page/' + index + '/' + width;
  try {
    await draft.decode();
    if (request === generation) { page.src = draft.src; page.hidden = false; }
  } catch { if (request === generation) status.textContent = 'Page unavailable'; }
}
prev.onclick = () => show(index - 1);
next.onclick = () => show(index + 1);
window.visualViewport?.addEventListener('resize', () => {
  clearTimeout(timer);
  timer = setTimeout(() => { if (count) show(index); }, 250);
});
try {
  count = Number(await (await fetch('/pdf-count')).text());
  if (!count) throw Error();
  show(0);
} catch { status.textContent = 'Could not open PDF'; }

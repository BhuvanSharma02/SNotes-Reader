const status = document.querySelector('#status');
const previous = document.querySelector('#previous');
const next = document.querySelector('#next');
const theme = document.querySelector('#color');
const layout = document.querySelector('#layout');
const stack = document.querySelector('#vertical');
const paged = document.querySelector('#paged');
const ink = document.querySelector('#ink');
const image = document.querySelector('#page');
const params = new URLSearchParams(location.search);
document.documentElement.dataset.appearance = params.get('appearance') || 'light';

const levels = {original: 1, medium: 1.5, bold: 2, full: 2.5};
try {
  const savedTheme = localStorage.getItem('page-theme');
  const savedInk = localStorage.getItem('ink-weight');
  if (['auto', 'dark', 'light'].includes(savedTheme)) theme.value = savedTheme;
  if (Object.prototype.hasOwnProperty.call(levels, savedInk)) ink.value = savedInk;
  if (localStorage.getItem('reader-layout') === 'vertical') layout.value = 'vertical';
} catch { }

let note;
let index = 0;
let generation = 0;
let pinching = false;
let zoomQuietUntil = 0;
function trackTouches(event) {
  if (pinching || event.touches.length > 1) zoomQuietUntil = performance.now() + 140;
  pinching = event.touches.length > 1;
}
for (const type of ['touchstart', 'touchend', 'touchcancel']) {
  document.addEventListener(type, trackTouches, {passive: true});
}
let lastScale = 1;
window.visualViewport?.addEventListener('resize', () => {
  const scale = window.visualViewport.scale;
  if (scale !== lastScale) zoomQuietUntil = performance.now() + 140;
  lastScale = scale;
});
const zooming = () => pinching || performance.now() < zoomQuietUntil;
let verticalObserver;
let layoutVersion = 0;
let scrollFrame = 0;
let previewNeeded = params.get('preview') === '1';
const cache = new Map();
const scrollCache = new Map();
const scrollCacheLimit = 48 * 1024 * 1024;
let scrollCacheBytes = 0;
const nextPaint = () => new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(resolve)));

function adjustInk(svg, multiplier) {
  if (multiplier === 1) return svg;
  // The renderer emits rounded line segments for pressure-sensitive pen strokes.
  return svg.replace(/<(?:line|polyline)\b[^>]*>/g, line => {
    if (!line.includes('stroke-linecap="round"') || line.includes('data-page-template')) return line;
    return line.replace(/stroke-width="([\d.]+)"/, (_, width) =>
      'stroke-width="' + (Number(width) * multiplier).toFixed(2) + '"');
  });
}

function renderKey(page) {
  return [page, theme.value, ink.value].join('/');
}

function pageImage(page) {
  const key = renderKey(page);
  if (cache.has(key)) return cache.get(key);
  const svg = adjustInk(note.render_svg(page, theme.value), levels[ink.value]);
  const blob = new Blob([svg], {type: 'image/svg+xml'});
  const url = URL.createObjectURL(blob);
  const decoded = new Image();
  decoded.src = url;
  const item = {url, size: blob.size, decoded, ready: decoded.decode()};
  // A preloaded image may fail before navigation requests it.
  item.ready.catch(() => {});
  cache.set(key, item);
  while (cache.size > 3) {
    const oldest = cache.keys().next().value;
    const evicted = cache.get(oldest);
    if (scrollCache.get(oldest)?.url !== evicted.url) URL.revokeObjectURL(evicted.url);
    cache.delete(oldest);
  }
  return item;
}

function savePreview(decoded) {
  if (!previewNeeded || !window.NotePreview) return;
  previewNeeded = false;
  try {
    const canvas = document.createElement('canvas');
    canvas.width = 200;
    canvas.height = 180;
    const context = canvas.getContext('2d');
    const scale = Math.max(canvas.width / decoded.naturalWidth, canvas.height / decoded.naturalHeight);
    const width = decoded.naturalWidth * scale;
    const height = decoded.naturalHeight * scale;
    context.fillStyle = '#dbdced';
    context.fillRect(0, 0, canvas.width, canvas.height);
    context.drawImage(decoded, (canvas.width - width) / 2, (canvas.height - height) / 2, width, height);
    window.NotePreview.save(canvas.toDataURL('image/jpeg', 0.8));
  } catch { }
}

function preload(page, request) {
  const work = () => {
    if (!zooming() && layout.value === 'paged' && request === generation && page < note.page_count) {
      try { pageImage(page); } catch { }
    }
  };
  if (window.requestIdleCallback) requestIdleCallback(work);
  else setTimeout(work, 80);
}

async function show(page) {
  const request = ++generation;
  index = page;
  previous.disabled = page === 0;
  next.disabled = page + 1 === note.page_count;
  if (!cache.has(renderKey(page))) {
    image.hidden = true;
    status.textContent = 'Loading page ' + (page + 1) + '…';
    await nextPaint();
  }
  if (request !== generation) return;
  try {
    const item = pageImage(page);
    // A cached page can still be decoding.
    if (!item.decoded.complete) {
      image.hidden = true;
      status.textContent = 'Loading page ' + (page + 1) + '…';
    }
    await item.ready;
    if (request !== generation) return;
    image.src = item.url;
    image.hidden = false;
    status.textContent = (page + 1) + ' / ' + note.page_count;
    if (page === 0) savePreview(item.decoded);
    preload(page + 1, request);
  } catch (error) {
    if (request !== generation) return;
    image.hidden = true;
    status.textContent = error.message || 'Could not render page';
  }
}

function cachedScrollPage(page) {
  const key = renderKey(page);
  const result = scrollCache.get(key);
  if (!result) return null;
  scrollCache.delete(key);
  scrollCache.set(key, result);
  return result.url;
}

function cacheScrollPage(key, item) {
  if (item.size > scrollCacheLimit || scrollCache.has(key)) return;
  while (scrollCacheBytes + item.size > scrollCacheLimit) {
    const oldest = scrollCache.keys().next().value;
    const entry = scrollCache.get(oldest);
    scrollCacheBytes -= entry.size;
    if (cache.get(oldest)?.url !== entry.url) URL.revokeObjectURL(entry.url);
    scrollCache.delete(oldest);
  }
  scrollCache.set(key, {url: item.url, size: item.size});
  scrollCacheBytes += item.size;
}

function attachScrollPage(slot, page, url) {
  const frame = document.createElement('img');
  frame.alt = 'Page ' + (page + 1);
  frame.src = url;
  slot.append(frame);
  slot.firstElementChild.hidden = true;
}

function position(page) {
  index = page;
  previous.disabled = page <= 0;
  next.disabled = page + 1 >= note.page_count;
  status.textContent = (page + 1) + ' / ' + note.page_count;
}

function renderVertical(page) {
  const version = ++layoutVersion;
  const nearby = new Set();
  let busy = false;
  const slots = [];
  const fragment = document.createDocumentFragment();
  for (let i = 0; i < note.page_count; i += 1) {
    const slot = document.createElement('section');
    slot.className = 'page-slot';
    slot.setAttribute('aria-label', 'Page ' + (i + 1));
    slot.dataset.page = i;
    const label = document.createElement('span');
    label.textContent = 'Page ' + (i + 1);
    slot.append(label);
    slots.push(slot);
    fragment.append(slot);
  }
  stack.replaceChildren(fragment);
  stack.scrollTop = Math.max(0, slots[page].offsetTop - slots[0].offsetTop);
  position(page);

  async function fillNext() {
    if (busy || version !== layoutVersion) return;
    const choices = [...nearby].filter(slot => !slot.querySelector('img') && !slot.dataset.failed);
    choices.sort((a, b) => Math.abs(Number(a.dataset.page) - index) - Math.abs(Number(b.dataset.page) - index));
    const slot = choices[0];
    if (!slot) return;
    busy = true;
    while (zooming() && version === layoutVersion) await new Promise(resolve => setTimeout(resolve, 80));
    await nextPaint();
    if (version !== layoutVersion) return;
    const number = Number(slot.dataset.page);
    try {
      if (nearby.has(slot)) {
        const cached = cachedScrollPage(number);
        if (cached) {
          attachScrollPage(slot, number, cached);
        } else {
          const key = renderKey(number);
          const item = pageImage(number);
          await item.ready;
          if (version !== layoutVersion) return;
          cacheScrollPage(key, item);
          if (nearby.has(slot) && !slot.querySelector('img')) attachScrollPage(slot, number, item.url);
          if (number === 0) savePreview(item.decoded);
        }
      }
    } catch {
      if (version === layoutVersion) {
        slot.dataset.failed = 'true';
        slot.firstElementChild.textContent = 'Page ' + (number + 1) + ' unavailable';
      }
    }
    busy = false;
    fillNext();
  }

  verticalObserver = new IntersectionObserver(entries => {
    for (const entry of entries) {
      const slot = entry.target;
      if (entry.isIntersecting) {
        nearby.add(slot);
        const pageNumber = Number(slot.dataset.page);
        const cached = cachedScrollPage(pageNumber);
        if (cached && !slot.querySelector('img')) attachScrollPage(slot, pageNumber, cached);
      } else {
        nearby.delete(slot);
        slot.querySelector('img')?.remove();
        slot.firstElementChild.hidden = false;
      }
    }
    fillNext();
  }, {root: stack, rootMargin: '45% 0px'});
  slots.forEach(slot => verticalObserver.observe(slot));
  stack.onscroll = () => {
    if (scrollFrame) return;
    scrollFrame = requestAnimationFrame(() => {
      scrollFrame = 0;
      if (version !== layoutVersion || slots.length < 2) return;
      if (stack.scrollTop > 0 && stack.scrollHeight - stack.clientHeight - stack.scrollTop <= 2) {
        position(slots.length - 1);
        return;
      }
      const step = slots[1].offsetTop - slots[0].offsetTop;
      if (step) position(Math.min(slots.length - 1, Math.floor((stack.scrollTop +
          Math.min(step * .45, stack.clientHeight / 3)) / step)));
    });
  };
}

function applyLayout() {
  ++generation;
  ++layoutVersion;
  verticalObserver?.disconnect();
  stack.onscroll = null;
  if (scrollFrame) cancelAnimationFrame(scrollFrame);
  scrollFrame = 0;
  const vertical = layout.value === 'vertical';
  paged.hidden = vertical;
  stack.hidden = !vertical;
  if (vertical) {
    image.removeAttribute('src');
    image.hidden = true;
    renderVertical(index);
  } else {
    stack.replaceChildren();
    show(index);
  }
}

function updateSetting(key, value) {
  try { localStorage.setItem(key, value); } catch { }
  applyLayout();
}

function navigate(page) {
  if (!note || page < 0 || page >= note.page_count) return;
  if (layout.value === 'vertical') {
    const slot = stack.children[page];
    stack.scrollTop = slot.offsetTop - stack.children[0].offsetTop;
    position(page);
  } else {
    show(page);
  }
}

layout.addEventListener('change', () => updateSetting('reader-layout', layout.value));
theme.addEventListener('change', () => updateSetting('page-theme', theme.value));
ink.addEventListener('change', () => updateSetting('ink-weight', ink.value));
previous.addEventListener('click', () => navigate(index - 1));
next.addEventListener('click', () => navigate(index + 1));

try {
  const {default: init, DocumentSession} = await import('./sdocx.js');
  const [, response] = await Promise.all([init(), fetch('/note.sdocx')]);
  if (!response.ok) throw new Error('Note file unavailable');
  note = new DocumentSession(new Uint8Array(await response.arrayBuffer()));
  if (!note.page_count) throw new Error('This note has no visible pages');
  theme.disabled = false;
  ink.disabled = false;
  layout.disabled = false;
  applyLayout();
} catch (error) {
  status.textContent = error.message || 'Could not open this note';
}

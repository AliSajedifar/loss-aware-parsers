import vue from '@vue/compiler-sfc';

// The all-block inventory is independent of Vue's single-script convenience slot.
// Quotes, comments, nested template elements and raw script/style text are respected.
export function inventory(source) {
  const blocks = [];
  let depth = 0, current, i = 0;
  const voids = new Set('area base br col embed hr img input link meta param source track wbr'.split(' '));
  while (i < source.length) {
    if (depth === 1 && current && ['script', 'style'].includes(current.tag)) {
      const re = new RegExp('</' + current.tag + '\\s*>', 'ig'); re.lastIndex = i;
      const m = re.exec(source);
      if (!m) throw new Error('VUE_UNCLOSED_RAW_BLOCK');
      blocks.push({ ...current, end: m.index }); current = undefined; depth = 0; i = re.lastIndex; continue;
    }
    const start = source.indexOf('<', i);
    if (start < 0) break;
    if (source.startsWith('<!--', start)) {
      const end = source.indexOf('-->', start + 4);
      if (end < 0) throw new Error('VUE_UNCLOSED_COMMENT');
      i = end + 3; continue;
    }
    let end = start + 1, quote = '';
    for (; end < source.length; end++) {
      const c = source[end];
      if (quote) { if (c === quote) quote = ''; }
      else if (c === '"' || c === "'") quote = c;
      else if (c === '>') break;
    }
    if (end === source.length) throw new Error('VUE_UNCLOSED_TAG');
    const token = source.slice(start, end + 1), m = /^<\s*(\/?)\s*([\w-]+)/.exec(token);
    i = end + 1;
    if (!m) continue;
    const tag = m[2].toLowerCase();
    if (m[1]) {
      if (depth === 1 && current) { blocks.push({ ...current, end: start }); current = undefined; }
      depth = Math.max(0, depth - 1);
    } else {
      if (depth === 0) current = { tag, start: i, attrs: token.slice(m[0].length, -1), open: start };
      if (voids.has(tag) || /\/\s*>$/.test(token)) {
        if (depth === 0) { blocks.push({ ...current, end: i }); current = undefined; }
      } else depth++;
    }
  }
  if (depth) throw new Error('VUE_UNCLOSED_BLOCK');
  return blocks;
}

export function extract(source) {
  const blocks = inventory(source);
  const descriptor = vue.parseComponent(source, { deindent: false, pad: false, outputSourceRange: true });
  const attributes=b=>Object.fromEntries([...b.attrs.matchAll(/([\w-]+)(?:\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s>]+)))?/g)].map(m=>[m[1],m[2]??m[3]??m[4]??'']));
  const ordinary = blocks.filter(b=>{const a=attributes(b);return b.tag==='script'&&!('setup' in a)&&!('src' in a)&&(!('lang' in a)||['js','javascript'].includes(a.lang));});
  // Qualify the production reader against exact original text; no deindent/padding accepted.
  for (const block of [descriptor.script, descriptor.template, ...descriptor.styles].filter(Boolean)) {
    if (source.slice(block.start, block.end) !== block.content) throw new Error('VUE_READER_SOURCE_MISMATCH');
    if (!blocks.some(b => b.start === block.start && b.end === block.end)) throw new Error('VUE_INVENTORY_MISMATCH');
  }
  return { blocks, ordinary, errors: descriptor.errors ?? [], duplicate: ordinary.length > 1 };
}

const { run: selected } = require('./order.cjs');
const { run: overwritten } = require('./unknown.cjs');
const { run: removed, safe, detached } = require('./deleted.cjs');
selected();
overwritten();
removed();
safe();
detached();

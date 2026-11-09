const ordered = require('./ordered.cjs');
const uncertain = require('./uncertain.cjs');
ordered(); uncertain();
function shadow(require, exports, module) { require('./safe.cjs'); exports.named = ordered; module.exports = ordered; }
scope.require('./safe.cjs');

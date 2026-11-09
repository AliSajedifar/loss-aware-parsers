export function ordinary() { return 1; }
ordinary();
(function exact() { return 2; })();
(() => 3)?.();
export function nested() { return (function inner() { return 4; })(); }
(flag ? function left() {} : function right() {})();
(function receiver() {}).call(null);
function shadow(ordinary) { ordinary(); }
let stale = () => 5;
stale = unknown;
stale();

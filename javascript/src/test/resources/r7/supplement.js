function outerKey() { return 'key'; }
class ScriptClass {
  uninitialized;
  #private;
  static #privateStatic;
  field = () => this;
  static { (() => this)(); }
  [outerKey()]() { return this; }
}
const object = { method() { return () => this; }, get value() { return 1; } };
const retained = 1;
function singleWith(value) { with (value) retained; return retained; }
function parenthesized(code) { (eval)(code); }

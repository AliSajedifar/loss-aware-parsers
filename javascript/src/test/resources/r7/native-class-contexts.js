const key = 'slot';
function chooseKey() { return key; }
function provide() { return key; }
class Base {
  method() { return this; }
  static method() { return this; }
}
class Derived extends Base {
  field = provide();
  #secret = provide();
  static field = provide();
  [chooseKey()] = provide();
  static { const boot = provide(); this.ready = boot; }
  constructor(...args) { super(...args); }
  method(value = provide()) {
    return () => [this.field, super.method(), arguments[0], value, this.#secret];
  }
  static method() { return super.method(); }
  get current() { return this.#secret; }
  set current(value) { this.#secret = value; }
}
class Other { #secret = 1; read() { return this.#secret; } }
const Anonymous = class { ready = provide(); };
const Self = class Inner { static make() { return Inner; } };
const assigned = function assigned() { return this; };
Derived.prototype.extra = assigned;
Derived.extra = assigned;
function isolatedWrites(object) { object.same = 1; object.same = 2; }

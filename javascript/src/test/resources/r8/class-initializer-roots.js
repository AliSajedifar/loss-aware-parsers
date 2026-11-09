function chooseBase() { return class {}; }
function chooseKey() { return 'value'; }
function supply() { return 1; }
class Holder {
  Child = class extends chooseBase() {
    [chooseKey()] = supply();
    static { supply(); }
    method() { return supply(); }
  };
}
function defaultClass(Klass = class extends chooseBase() {
  [chooseKey()]() { return supply(); }
}) { return Klass; }

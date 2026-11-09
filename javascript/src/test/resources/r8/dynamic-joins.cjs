const outside = 1;
class Base {}
const safe = require('./dep.cjs');
const SafeClass = class extends Base {};
function intercepted(box) {
  with (box) {
    const maybe = require('./dep.cjs');
    const Candidate = class extends Base {};
    let local = 1;
    local;
  }
  return require('./dep.cjs');
}
function defaultBeforeBodyEval(code, value = outside) {
  eval(code);
  return [value, outside];
}

const outerName = 7;
function ordinary(value) {
  const arrow = () => [this, arguments[0], value];
  function inner() { return [this, arguments[0]]; }
  return [arrow, inner];
}
function strictScope() { 'use strict'; return function inherited() { return this; }; }
function selfInitializer() { const self = self; return self; }
function delayed() { const read = () => later; let later = 3; return read; }
function directCandidate(code) { eval(code); return possibleAdded; }
function localEval() { const eval = function pass(value) { return value; }; return eval('ignored'); }
function indirect(code) { return (0, eval)(code); }
function member(object, code) { return object.eval(code); }
function dynamic(object) { with (object) { let inside = 1; inside; outerName; } }

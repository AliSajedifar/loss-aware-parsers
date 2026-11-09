const prop = 'name', outer = 7, source = {}, tail = [];
let x, renamed, rest;
const {[prop]: _, nested: [first = outer, , ...others], ...remaining} = source;
({name: renamed = outer, nested: [x, , ...rest]} = source);
const obj = {};
([obj[prop], x = outer, ...rest] = tail);
function sample({name: local = outer} = source, next = later, later = 1, ...args) {
  let outer = 99;
  return [local, next, later, args];
}
try { throw source; } catch ({message: caught = outer, ...extra}) { x = caught; }
var repeated; var repeated;
for ([x] of tail) { x; }
const arrays = [[], [x,], [,], [x,,], [,,x,...tail], [/* comma , */ , 'a,b', [x,,], ...tail,]];
const duplicate = {same: x, ...source, same: renamed};
function selfDefault(self = self) { return self; }
function missingDefault(value = bodyOnly) { let bodyOnly = 1; return value; }
const {picked} = function provided() {}; picked();
const {selfLexical = selfLexical} = source;
function delayedDefault(thunk = () => laterDefault, laterDefault = 1) { return thunk; }
const unicode = ['😀',,];
const lineComment = [// comment ,
, x,];
{ var {blockValue} = source; }
try {} catch ({caughtSelf = caughtSelf}) {}

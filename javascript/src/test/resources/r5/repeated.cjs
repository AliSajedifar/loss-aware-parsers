function twice() {} function twice() {}
function duplicateParameters(value, value) { return value; }
function restPattern(...[head, ...tail]) { return head; }
let target = {}, source = {};
({...target.rest} = source);

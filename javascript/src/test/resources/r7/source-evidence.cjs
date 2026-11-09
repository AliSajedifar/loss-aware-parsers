#!/usr/bin/env node
/** Source data only: never execute this fixture. */
const nil = null;
const big = 9007199254740993n;
const number = -1.25;
const lone = '\uD800';
const regex = /(?<captureName>a)/u;
const text = `raw ${number}`;
const object = { same: 1, ...{}, same: 2 };
typeof missing;
delete object.same;
return nil;

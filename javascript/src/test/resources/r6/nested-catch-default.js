const scopeValue = 7;
try {} catch ({
  probe = function nested(value = scopeValue) {
    var scopeValue = 99;
    return value + scopeValue;
  }
}) {}
try {} catch ({ caughtSelf = caughtSelf }) {}

const first = 7, localName = 8;
try {} catch ({
  probe = function localName(first = 1, second = first, again = localName) {
    return second;
  }
}) {}

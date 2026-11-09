class EscapedOuter {
  #\u0078 = 1;
  build() { return class Inner { read(object) { return object.#x; } }; }
}
class PrivatePair {
  get #pair() { return 1; }
  set #pair(value) {}
  read(object) { return object.#pair; }
}

class PrivateOuter {
  #shared = 1;
  #Parent;
  build() {
    return class Inner {
      read(object) { return object.#shared; }
    };
  }
  shadow() {
    return class InnerShadow {
      #shared = 2;
      read(object) { return object.#shared; }
    };
  }
  heritage(object) {
    return class InnerHeritage extends object.#Parent {};
  }
}

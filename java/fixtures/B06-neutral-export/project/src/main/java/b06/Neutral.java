package b06;

// file-owned comment
@interface Flag {
  int value() default 7;
}

/** Neutral documentation. */
@Flag
final class Neutral {
  // field adjacency
  String field;
  class Member {}

  void source() {
    class Local {}
    Object anonymous = new Object() {};
    field.toString();
    target();
    missing();
  }

  void target() {}
}

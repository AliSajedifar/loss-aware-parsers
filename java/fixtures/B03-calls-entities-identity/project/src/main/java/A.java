@interface Marker {}

enum Choice { ONE }

record Pair(int value) {}

class A {
  class Member {}

  void run() {
    class Local {}
    Object anonymous = new Object() {};
    missing();
  }
}

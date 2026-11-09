package app;

import dep.Missing;

class UsesMissing {
  Missing field;

  void run() {
    Missing.call();
    local();
  }

  void local() {}
}

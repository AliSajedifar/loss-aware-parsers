package b05;

enum Mode { FAST, SAFE }

@interface Nested {
  String value();
}

@interface Config {
  int number();
  int defaulted() default 7;
  String[] names();
  Mode mode();
  Class<?> type();
  Nested nested();
}

@Config(number = Constants.NUMBER, names = {"a", "b"}, mode = Mode.FAST,
        type = String.class, nested = @Nested("inside"))
final class Annotated {}

final class Constants {
  static final int NUMBER = 11;
}

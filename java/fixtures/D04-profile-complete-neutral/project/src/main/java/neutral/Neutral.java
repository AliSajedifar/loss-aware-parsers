package neutral;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import java.util.function.Supplier;

@Marker("fixture")
final class Neutral extends Support implements Runnable {
  private final Support field = new Support("field");
  static { new Support(); }
  { helper(); }

  Neutral(String parameter) {
    super(parameter);
  }

  static class Nested {
    Support implicit = new Support();
  }

  @Override
  public void run() {
    Support local = new Support(field.value());
    class Local { Support value() { return local; } }
    List<Support> platform = new ArrayList<>();
    platform.add(new Local().value());
    Supplier<Support> constructorReference = Support::new;
    Function<String, Support> overloadedConstructorReference = Support::new;
    Supplier<String> methodReference = field::value;
    helper();
    constructorReference.get();
    overloadedConstructorReference.apply(methodReference.get());
  }

  private void helper() {}
}

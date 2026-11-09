package collision;

final class DependencyConsumer {
    String run() {
        return new Event("value").value1();
    }
}

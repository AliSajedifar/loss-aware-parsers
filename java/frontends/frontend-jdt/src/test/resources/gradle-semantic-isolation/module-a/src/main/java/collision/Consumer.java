package collision;

public final class Consumer {
    public String consume() {
        Event event = new Event("one", "two", "three");
        System.nanoTime();
        return event.value1().trim();
    }
}

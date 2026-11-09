package collision;

public final class AmbiguousConsumer {
    public Event consume() {
        return new Event("one");
    }
}

package plt;

/** Fails to enable. */
public final class Thrower extends Base {
    @Override
    protected void run() {
        throw new IllegalStateException("thrown on purpose");
    }
}

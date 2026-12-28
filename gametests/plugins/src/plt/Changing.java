package plt;

import org.bukkit.entity.Cow;

/** Its jar is replaced by the one from src-changed before the second start. */
public final class Changing extends Base {
    @Override
    protected void run() {
        Kit.fact(this.getName(), "version", "1 " + Cow.class.getSimpleName());
    }
}

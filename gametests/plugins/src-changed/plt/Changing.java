package plt;

import org.bukkit.entity.Cow;

/** The version of this plugin installed before the second start. */
public final class Changing extends Base {
    @Override
    protected void run() {
        Kit.fact(this.getName(), "version", "2 " + Cow.class.getSimpleName());
    }
}

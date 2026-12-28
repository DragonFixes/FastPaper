package plt;

import org.bukkit.entity.Cow;

/** Its api-version predates AbstractCow, so the server rewrites Cow to AbstractCow in this class. */
public final class OldApi extends Base {
    @Override
    protected void run() {
        Kit.fact(this.getName(), "cow", Cow.class.getSimpleName());
        Kit.fact(this.getName(), "source", this.getClass().getProtectionDomain().getCodeSource().getLocation().getPath().replaceAll(".*/", ""));
        Kit.fact(this.getName(), "package", this.getClass().getPackage().getName());
    }
}

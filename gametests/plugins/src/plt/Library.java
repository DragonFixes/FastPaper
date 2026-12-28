package plt;

import com.vdurmont.semver4j.Semver;

/** Uses a class from {@code libraries:} in its plugin.yml. */
public final class Library extends Base {
    @Override
    protected void run() {
        Kit.fact(this.getName(), "library", new Semver("1.2.3").isGreaterThan("1.2.2"));
    }
}

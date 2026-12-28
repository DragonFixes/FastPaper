# Plugin loading check

Starts a real FastPaper jar on 127.0.0.1 with about 40 small plugins and checks how they were loaded and enabled. Run it
after any change to plugin loading (`io.papermc.paper.fastpaper.plugins`, `io.papermc.paper.plugin`).

```powershell
gametests\plugins\plugin-loading-check.bat                          # both modes, newest jar in deploy\
gametests\plugins\plugin-loading-check.bat -Mode async -Repeat 10   # look for races, with random delays
gametests\plugins\plugin-loading-check.bat -Jar old.jar -Mode serial   # a jar without async enabling
```

It needs a JDK 25, node, and internet access for one small Maven library. At most two servers with 2 GB each run at once.

| File | What |
|---|---|
| `plugin-loading-check.mjs` | The plugin list (`PLUGINS`), the starts and the checks |
| `src/plt/` | Plugin sources; one class can be used by several plugins with different `config.yml` values |
| `src-changed/plt/` | The version of `Changing` that is installed before the second start |

Each plugin appends to `<start>.tsv`: `event` lines carry times and threads, and `fact` lines have to be the same with async
enabling on and off. Logs are next to it in `paper-server/build/plugin-loading-check/<mode>/`. If a server hangs, its thread
dump is in `<start>-threads.txt`.

`AllEarlier`, `LookupAsker`, `LockAsker` and `ServiceAsker` need plugins they do not declare. Their names make them load
later than those plugins; the check reports `test setup` if the load order ever changes.

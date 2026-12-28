package org.bukkit.plugin.java;

import io.papermc.paper.plugin.loader.library.impl.MavenLibraryResolver;
import java.io.File;
import java.net.MalformedURLException;
import java.net.URL;
import java.net.URLClassLoader;
import java.util.ArrayList;
import java.util.List;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.apache.maven.repository.internal.MavenRepositorySystemUtils;
import org.bukkit.plugin.PluginDescriptionFile;
import org.eclipse.aether.DefaultRepositorySystemSession;
import org.eclipse.aether.RepositorySystem;
import org.eclipse.aether.artifact.Artifact;
import org.eclipse.aether.artifact.DefaultArtifact;
import org.eclipse.aether.collection.CollectRequest;
import org.eclipse.aether.connector.basic.BasicRepositoryConnectorFactory;
import org.eclipse.aether.graph.Dependency;
import org.eclipse.aether.impl.DefaultServiceLocator;
import org.eclipse.aether.repository.LocalRepository;
import org.eclipse.aether.repository.RemoteRepository;
import org.eclipse.aether.repository.RepositoryPolicy;
import org.eclipse.aether.resolution.ArtifactResult;
import org.eclipse.aether.resolution.DependencyRequest;
import org.eclipse.aether.resolution.DependencyResolutionException;
import org.eclipse.aether.resolution.DependencyResult;
import org.eclipse.aether.spi.connector.RepositoryConnectorFactory;
import org.eclipse.aether.spi.connector.transport.TransporterFactory;
import org.eclipse.aether.transfer.AbstractTransferListener;
import org.eclipse.aether.transfer.TransferEvent;
import org.eclipse.aether.transport.http.HttpTransporterFactory;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

// Paper start
/**
 * @hidden
 */
@org.jetbrains.annotations.ApiStatus.Internal
public class LibraryLoader {
// Paper end

    private final Logger logger;
    private final RepositorySystem repository;
    private final DefaultRepositorySystemSession session;
    private final List<RemoteRepository> repositories;
    public static java.util.function.BiFunction<URL[], ClassLoader, URLClassLoader> LIBRARY_LOADER_FACTORY; // Paper - bytecode rewriting hook

    private static List<RemoteRepository> getRepositories() {
        if (MavenLibraryResolver.CUSTOM_MAVEN_CENTRAL_MIRROR_REPO  != null) return List.of(MavenLibraryResolver.CUSTOM_MAVEN_CENTRAL_MIRROR_REPO ); // Leaf - Configurable LibraryLoader maven repos
        return List.of(new RemoteRepository.Builder("central", "default", MavenLibraryResolver.MAVEN_CENTRAL_DEFAULT_MIRROR).build());
    }

    public LibraryLoader(@NotNull Logger logger) {
        this.logger = logger;

        DefaultServiceLocator locator = MavenRepositorySystemUtils.newServiceLocator();
        locator.addService(RepositoryConnectorFactory.class, BasicRepositoryConnectorFactory.class);
        locator.addService(TransporterFactory.class, HttpTransporterFactory.class);

        this.repository = locator.getService(RepositorySystem.class);
        this.session = MavenRepositorySystemUtils.newSession();

        session.setSystemProperties(System.getProperties()); // Paper - paper plugins, backport system properties fix for transitive dependency parsing, see #10116
        session.setChecksumPolicy(RepositoryPolicy.CHECKSUM_POLICY_FAIL);
        session.setLocalRepositoryManager(repository.newLocalRepositoryManager(session, new LocalRepository("libraries")));
        session.setTransferListener(new AbstractTransferListener() {
            @Override
            public void transferStarted(@NotNull TransferEvent event) {
                if (JavaPluginLoader.logDownloads && !JavaPluginLoader.SuppressLibraryLoaderLogger) // Gale - Purpur - do not log plugin library loads
                logger.log(Level.INFO, "Downloading {0}", event.getResource().getRepositoryUrl() + event.getResource().getResourceName());
            }
        });

        // SPIGOT-7638: Add system properties,
        // since JdkVersionProfileActivator needs 'java.version' when a profile has the 'jdk' element
        // otherwise it will silently fail and not resolves the dependencies in the affected pom.
        session.setSystemProperties(System.getProperties());
        session.setReadOnly();

        this.repositories = repository.newResolutionRepositories(session, getRepositories());
    }

    @Nullable
    public ClassLoader createLoader(@NotNull PluginDescriptionFile desc) {
        // Paper start - plugin loader api
        return this.createLoader(desc, null);
    }

    // FastPaper start - resolve plugin libraries ahead of time
    /**
     * The library files of one plugin, resolved before its class loader is created.
     *
     * @param files the resolved files, in class path order
     * @param downloads the resources that were downloaded, for the log
     * @hidden
     */
    @org.jetbrains.annotations.ApiStatus.Internal
    @org.jspecify.annotations.NullMarked
    public record ResolvedLibraries(List<java.nio.file.Path> files, List<String> downloads) {
    }

    /**
     * Resolves the libraries of a plugin without logging or creating a class loader. Safe to call from several
     * threads: the resolver locks each artifact while it reads or downloads it, and moves finished downloads into
     * place.
     *
     * @param desc the plugin
     * @return the resolved libraries
     * @hidden
     */
    @org.jetbrains.annotations.ApiStatus.Internal
    public @NotNull ResolvedLibraries resolveLibraries(@NotNull PluginDescriptionFile desc) {
        // Downloads are collected instead of logged, because the settings that silence them may not be loaded yet.
        // The transfer threads belong to the resolver, so each call needs its own listener and therefore its own session.
        final List<String> downloads = java.util.Collections.synchronizedList(new ArrayList<>());
        final DefaultRepositorySystemSession quietSession = new DefaultRepositorySystemSession(this.session);
        quietSession.setTransferListener(new AbstractTransferListener() {
            @Override
            public void transferStarted(@NotNull TransferEvent event) {
                downloads.add(event.getResource().getRepositoryUrl() + event.getResource().getResourceName());
            }
        });
        quietSession.setReadOnly();
        final List<java.nio.file.Path> files = this.resolve(quietSession, desc);
        return new ResolvedLibraries(files, List.copyOf(downloads));
    }

    private List<java.nio.file.Path> resolve(DefaultRepositorySystemSession session, PluginDescriptionFile desc) {
        List<Dependency> dependencies = new ArrayList<>();
        for (String library : desc.getLibraries()) {
            Artifact artifact = new DefaultArtifact(library);
            Dependency dependency = new Dependency(artifact, null);

            dependencies.add(dependency);
        }
        if (dependencies.isEmpty()) {
            return List.of();
        }

        DependencyResult result;
        try {
            result = repository.resolveDependencies(session, new DependencyRequest(new CollectRequest((Dependency) null, dependencies, repositories), null));
        } catch (DependencyResolutionException ex) {
            throw new RuntimeException("Error resolving libraries", ex);
        }

        List<java.nio.file.Path> files = new ArrayList<>();
        for (ArtifactResult artifact : result.getArtifactResults()) {
            files.add(artifact.getArtifact().getFile().toPath());
        }
        return files;
    }
    // FastPaper end - resolve plugin libraries ahead of time

    @Nullable
    public ClassLoader createLoader(@NotNull PluginDescriptionFile desc, java.util.@Nullable List<java.nio.file.Path> paperLibraryPaths) {
        // FastPaper start - resolve plugin libraries ahead of time
        return this.createLoader(desc, paperLibraryPaths, () -> null);
    }

    /**
     * Creates the library class loader of a plugin.
     *
     * @param desc the plugin
     * @param paperLibraryPaths extra library files, or {@code null}
     * @param prepared gives the result of {@link #resolveLibraries}, or {@code null} to resolve the libraries here
     * @return the class loader, or {@code null} when the plugin has no libraries
     * @hidden
     */
    @org.jetbrains.annotations.ApiStatus.Internal
    @Nullable
    public ClassLoader createLoader(@NotNull PluginDescriptionFile desc, java.util.@Nullable List<java.nio.file.Path> paperLibraryPaths, java.util.function.@NotNull Supplier<@Nullable ResolvedLibraries> prepared) {
        // FastPaper end - resolve plugin libraries ahead of time
        if (desc.getLibraries().isEmpty() && paperLibraryPaths == null) {
            // Paper end - plugin loader api
            return null;
        }
        if (JavaPluginLoader.logStartLoadLibrariesForPlugin && !JavaPluginLoader.SuppressLibraryLoaderLogger) // Gale - Purpur - do not log plugin library loads
        logger.log(Level.INFO, "[{0}] Loading {1} libraries... please wait", new Object[]
            {
                java.util.Objects.requireNonNullElseGet(desc.getPrefix(), desc::getName), desc.getLibraries().size() // Paper - use configured log prefix
            });

        // FastPaper start - resolve plugin libraries ahead of time
        final List<java.nio.file.Path> resolvedFiles;
        final ResolvedLibraries resolved = desc.getLibraries().isEmpty() ? null : prepared.get();
        if (resolved != null) {
            if (JavaPluginLoader.logDownloads && !JavaPluginLoader.SuppressLibraryLoaderLogger) { // Gale - Purpur - do not log plugin library loads
                for (final String download : resolved.downloads()) {
                    logger.log(Level.INFO, "Downloading {0}", download);
                }
            }
            resolvedFiles = resolved.files();
        } else {
            resolvedFiles = this.resolve(this.session, desc);
        }
        // FastPaper end - resolve plugin libraries ahead of time

        List<URL> jarFiles = new ArrayList<>();
        List<java.nio.file.Path> jarPaths = new ArrayList<>(); // Paper - remap libraries
        // Paper start - plugin loader api
        if (paperLibraryPaths != null) jarPaths.addAll(paperLibraryPaths);
        jarPaths.addAll(resolvedFiles); // FastPaper - resolve plugin libraries ahead of time
        // Paper end - plugin loader api
        // Paper start - remap libraries
        for (java.nio.file.Path path : jarPaths) {
            File file = path.toFile();
            // Paper end - remap libraries

            URL url;
            try {
                url = file.toURI().toURL();
            } catch (MalformedURLException ex) {
                throw new AssertionError(ex);
            }

            jarFiles.add(url);
            if (JavaPluginLoader.logLibraryLoaded && !JavaPluginLoader.SuppressLibraryLoaderLogger) // Gale - Purpur - do not log plugin library loads
            logger.log(Level.INFO, "[{0}] Loaded library {1}", new Object[]
                {
                    java.util.Objects.requireNonNullElseGet(desc.getPrefix(), desc::getName), file // Paper - use configured log prefix
                });
        }

        // Paper start - bytecode rewriting hook
        URLClassLoader loader;
        if (LIBRARY_LOADER_FACTORY == null) {
            loader = new URLClassLoader(jarFiles.toArray(new URL[jarFiles.size()]), getClass().getClassLoader());
        } else {
            loader = LIBRARY_LOADER_FACTORY.apply(jarFiles.toArray(new URL[jarFiles.size()]), getClass().getClassLoader());
        }
        // Paper end - bytecode rewriting hook

        return loader;
    }
}

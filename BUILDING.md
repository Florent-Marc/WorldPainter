# Building WorldPainter

Use Maven 3.9 and a JDK 17. Set `JAVA_HOME` to that JDK and put its
`bin` directory first on `PATH`. Check the runtime with `mvn -version`.

## Maven toolchain

Add the following JDK entry to `~/.m2/toolchains.xml`, replacing the example
path with the absolute path to your JDK. Keep any existing toolchains.

```xml
<toolchains>
  <toolchain>
    <type>jdk</type>
    <provides><version>17</version></provides>
    <configuration><jdkHome>/path/to/jdk-17</jdkHome></configuration>
  </toolchain>
</toolchains>
```

## Build and run

From the repository root, run these commands in a graphical session.

```sh
cd WorldPainter
mvn -pl WPGUI -am clean install -DskipTests
mvn -pl WPGUI dependency:tree
mvn -pl WPGUI -Dtest=DockingManagerTest test
mvn -pl WPGUI exec:exec
```

The first build needs access to Maven Central and the WorldPainter repositories.
Maven resolves [Modern Docking](https://github.com/andrewauclair/ModernDocking)
(`io.github.andrewauclair:modern-docking-single-app:1.4.10`) and its API
automatically. The Swing entry point is `org.pepsoft.worldpainter.Main`.

Panel layouts are stored as Modern Docking XML in separate configuration
fields. When only a legacy layout is present, WorldPainter starts with the
default panel arrangement and keeps the legacy data.

## Develop WorldPainter
For a few pointers, pitfalls and gotchas about developing WorldPainter, see [this page](https://www.worldpainter.net/trac/wiki/DevelopingWorldPainter).

## More details
For a more detailed description of the build process, see: https://www.worldpainter.net/doc/building.

## Automatic builds from master

A successful push build on `master` publishes a GitHub prerelease with a
`WorldPainter-java17.zip` asset. Extract the archive and run this command from
the extracted `WorldPainter` directory in a graphical session with Java 17.

```sh
java -cp "lib/*" org.pepsoft.worldpainter.Main
```

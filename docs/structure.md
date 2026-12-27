# Structure

```
AGENTS.md                     principles and rules for contributors
README.md, LICENSE
app/
  build.gradle.kts            versions and dependencies
  src/main/
    AndroidManifest.xml       the activity, the TV input, background jobs, the TUNE intent
    java/io/github/vasilkalchev/bglivetv/   all the code, with a map in its AGENTS.md
    res/
      values/, values-bg/     texts in English and Bulgarian, colors, styles
      layout/                 the screen and the rows and cards in it
      drawable/, color/       icons, backgrounds, the TV banner
      mipmap-*/               launcher icon
      xml/tv_input.xml        describes the TV input to Android
  src/test/                   unit tests that run on the computer
docs/                         this documentation and its screenshots
gradle/, gradlew*             the Gradle wrapper
```

The code is one package of about 30 files. The [code map](../app/src/main/java/io/github/vasilkalchev/bglivetv/AGENTS.md)
says which file does what.

Keep these out of the repository: `local.properties`, `keystore.properties`, signing keys, stream tokens and channel logos (the app downloads those).

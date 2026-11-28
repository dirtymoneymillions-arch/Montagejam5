set -e
mkdir -p app/src/main/java/com/beateditor
cp app_build.gradle.kts app/build.gradle.kts
cp proguard-rules.pro app/proguard-rules.pro
cp AndroidManifest.xml app/src/main/AndroidManifest.xml
cp Model.kt app/src/main/java/com/beateditor/Model.kt
cp BeatAnalyzer.kt app/src/main/java/com/beateditor/BeatAnalyzer.kt
cp Exporter.kt app/src/main/java/com/beateditor/Exporter.kt
cp EditorViewModel.kt app/src/main/java/com/beateditor/EditorViewModel.kt
cp MainActivity.kt app/src/main/java/com/beateditor/MainActivity.kt
mkdir -p app/src/main/res/drawable
cp ic_launcher.xml app/src/main/res/drawable/ic_launcher.xml

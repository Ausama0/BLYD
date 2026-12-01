# CI

Android CI runs tests and builds the github debug and optimized release variants using
JDK 17, SDK 36, NDK 29.0.14206865 and CMake 3.22.1. CI release artifacts are unsigned;
release APKs are signed locally with a key that never enters the repository.

BLYD does not publish a website: DiAuto's GitHub Pages workflow was removed. The `site/`
folder is DiAuto's download site, kept only as upstream history.

allprojects {
    repositories {
        // 本地 Flutter 引擎 jar 镜像：避免每次构建都从 storage.googleapis.com 拉取
        // 与当前 SDK 版本匹配的 io.flutter:*_release 构件（离线/代理环境会长时间挂起）。
        val localFlutterRepo = file("D:/fqapp-toolchain/local-flutter-maven")
        if (localFlutterRepo.isDirectory) {
            maven { url = uri(localFlutterRepo) }
        }
        val useMirrors = providers.environmentVariable("PEAREAD_USE_MAVEN_MIRRORS")
            .orNull?.equals("false", ignoreCase = true) != true
        if (useMirrors) {
            maven { url = uri("https://maven.aliyun.com/repository/google") }
            maven { url = uri("https://maven.aliyun.com/repository/central") }
            maven { url = uri("https://maven.aliyun.com/repository/public") }
        }
        google()
        mavenCentral()
    }
}

val newBuildDir: Directory =
    rootProject.layout.buildDirectory
        .dir("../../build")
        .get()
rootProject.layout.buildDirectory.value(newBuildDir)

subprojects {
    val newSubprojectBuildDir: Directory = newBuildDir.dir(project.name)
    project.layout.buildDirectory.value(newSubprojectBuildDir)
}
subprojects {
    project.evaluationDependsOn(":app")
}

tasks.register<Delete>("clean") {
    delete(rootProject.layout.buildDirectory)
}

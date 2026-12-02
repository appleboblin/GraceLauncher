{
  description = "GraceLauncher Android build environment";

  inputs.nixpkgs.url = "github:NixOS/nixpkgs/nixos-unstable";

  outputs = { self, nixpkgs }:
    let
      systems = [ "x86_64-linux" "aarch64-linux" ];
      forAllSystems = f: nixpkgs.lib.genAttrs systems (system: f (import nixpkgs {
        inherit system;
        config = {
          allowUnfree = true;
          android_sdk.accept_license = true;
        };
      }));

      # Keep in sync with app/build.gradle.kts (compileSdk, buildToolsVersion).
      platformVersion = "37.0";
      buildToolsVersion = "36.1.0";
    in
    {
      devShells = forAllSystems (pkgs:
        let
          android = pkgs.androidenv.composeAndroidPackages {
            platformVersions = [ platformVersion ];
            buildToolsVersions = [ buildToolsVersion ];
            includeEmulator = false;
            includeSystemImages = false;
            includeNDK = false;
          };
          sdk = "${android.androidsdk}/libexec/android-sdk";
          jdk = pkgs.jdk21;
        in
        {
          default = pkgs.mkShell {
            # androidsdk also provides platform-tools (adb).
            packages = [ android.androidsdk jdk ];

            ANDROID_HOME = sdk;
            ANDROID_SDK_ROOT = sdk;
            JAVA_HOME = jdk.home;
            # Gradle downloads a dynamically linked aapt2 from Maven that cannot run on
            # NixOS; point AGP at the SDK's patched copy instead.
            GRADLE_OPTS = "-Dorg.gradle.project.android.aapt2FromMavenOverride=${sdk}/build-tools/${buildToolsVersion}/aapt2";
          };
        });
    };
}

{
  description = "ANSImuz - a lightweight fast TUI to stream music with yt-music & spotify";

  inputs.nixpkgs.url = "github:NixOS/nixpkgs/nixos-unstable";

  outputs =
    { self, nixpkgs }:
    let
      # Only x86_64-linux is built.
      systems = [ "x86_64-linux" ];
      forAllSystems = f: nixpkgs.lib.genAttrs systems (system: f nixpkgs.legacyPackages.${system});

      cargoToml = nixpkgs.lib.importTOML ./Cargo.toml;
      version = cargoToml.package.version;

      # Only the files the build actually needs, so README/website edits don't trigger rebuilds.
      src = nixpkgs.lib.fileset.toSource {
        root = ./.;
        fileset = nixpkgs.lib.fileset.unions [
          ./Cargo.toml
          ./Cargo.lock
          ./build.rs
          ./ascii.art # include_str! in src/ui/components/logo.rs
          ./src
          ./native
          ./vendor
          ./backend
          ./assets
          ./tests
        ];
      };
    in
    {
      packages = forAllSystems (pkgs: rec {
        ansimuz = pkgs.callPackage ./nix/package.nix { inherit src version; };
        default = ansimuz;
      });

      overlays.default = final: _prev: {
        ansimuz = final.callPackage ./nix/package.nix { inherit src version; };
      };

      devShells = forAllSystems (
        pkgs:
        let
          ansimuz = self.packages.${pkgs.stdenv.hostPlatform.system}.ansimuz;
        in
        {
          default = pkgs.mkShell {
            inputsFrom = [ ansimuz ];
            packages = [
              pkgs.cargo
              pkgs.rustc
              pkgs.clippy
              pkgs.rustfmt
              pkgs.rust-analyzer
              pkgs.quickjs-ng
            ];
            # inputsFrom does not carry over the package's env, and the embedded
            # interpreter never runs the withPackages wrapper, so point PyO3 and
            # `cargo run` at the same Python env the package is built with.
            shellHook = ''
              export ANSIMUZ_DATA_DIR=$PWD
              export PYO3_PYTHON=${ansimuz.pythonEnv}/bin/python3
              export PYTHONHOME=${ansimuz.pythonEnv}
            '';
          };
        }
      );

      formatter = forAllSystems (pkgs: pkgs.nixfmt);
    };
}

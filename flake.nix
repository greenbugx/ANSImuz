{
  description = "ANSImuz - a lightweight fast TUI to stream music with yt-music & spotify";

  inputs.nixpkgs.url = "github:NixOS/nixpkgs/nixos-unstable";

  outputs =
    { self, nixpkgs }:
    let
      systems = [
        "x86_64-linux"
        "aarch64-linux"
      ];
      forAllSystems = f: nixpkgs.lib.genAttrs systems (system: f nixpkgs.legacyPackages.${system});

      cargoToml = nixpkgs.lib.importTOML ./Cargo.toml;
      version = "${cargoToml.package.version}-${self.shortRev or self.dirtyShortRev or "dirty"}";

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

      devShells = forAllSystems (pkgs: {
        default = pkgs.mkShell {
          inputsFrom = [ self.packages.${pkgs.stdenv.hostPlatform.system}.ansimuz ];
          packages = [
            pkgs.cargo
            pkgs.rustc
            pkgs.clippy
            pkgs.rustfmt
            pkgs.rust-analyzer
            pkgs.quickjs-ng
          ];
          shellHook = ''
            export ANSIMUZ_DATA_DIR=$PWD
          '';
        };
      });

      formatter = forAllSystems (pkgs: pkgs.nixfmt);
    };
}

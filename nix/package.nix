{
  lib,
  rustPlatform,
  pkg-config,
  aws-lc,
  cacert,
  makeWrapper,
  python3,
  mpv-unwrapped,
  quickjs-ng,
  src,
  version,
}:

let
  pythonEnv = python3.withPackages (ps: [
    ps.pillow
    ps.requests
    ps.ytmusicapi
    ps.yt-dlp
    ps.yt-dlp-ejs
    (ps.callPackage ./python-spotifyscraper.nix { })
  ]);
in
rustPlatform.buildRustPackage {
  pname = "ansimuz";
  inherit version src;

  cargoLock.lockFile = ../Cargo.lock;

  nativeBuildInputs = [
    pkg-config
    makeWrapper
  ];

  buildInputs = [
    aws-lc # aws-lc-sys (reqwest rustls backend) links the system library; nixpkgs sets AWS_LC_SYS_USE_SYSTEM=1
    mpv-unwrapped # provides libmpv + mpv.pc for build.rs
    pythonEnv
  ];

  env = {
    # pyo3 links against this interpreter's libpython.
    PYO3_PYTHON = "${pythonEnv}/bin/python3";
    # Baked in at compile time via option_env! in src/paths.rs.
    ANSIMUZ_DATA_DIR = "${placeholder "out"}/share/ansimuz";
  };

  # Mirrors upstream CI: native-mpv tests are not thread safe and need a null audio output.
  dontUseCargoParallelTests = true;
  # reqwest clients are built in tests and refuse to start without a CA bundle.
  nativeCheckInputs = [ cacert ];
  preCheck = ''
    export HOME=$TMPDIR
    # env.ANSIMUZ_DATA_DIR is only meant as the compile-time default; at test time
    # $out is still empty, so let paths::data_dir() fall back to the source tree.
    unset ANSIMUZ_DATA_DIR
    export ANSIMUZ_MPV_AO=null
    # Fail instead of skipping native-mpv smoke tests when libmpv can't initialize.
    export ANSIMUZ_REQUIRE_MPV=1
    export PYTHONHOME=${pythonEnv}
  '';

  postInstall = ''
    mkdir -p $out/share/ansimuz
    cp -r backend assets $out/share/ansimuz/

    # The embedded interpreter must see the same Python env it was linked against,
    # and yt-dlp needs a JS runtime. The upstream prebuilt QuickJS binary won't run
    # on NixOS, so put nixpkgs' quickjs-ng on PATH; backend/providers/ytdlp/runtime.py
    # finds it with shutil.which("qjs").
    wrapProgram $out/bin/ansimuz \
      --set PYTHONHOME ${pythonEnv} \
      --prefix PATH : ${lib.makeBinPath [ quickjs-ng ]}
  '';

  # Offline self-test of the installed, wrapped binary (embedded Python, yt-dlp,
  # yt-dlp-ejs and the QuickJS solver), matching the CI `--self-test` step.
  doInstallCheck = true;
  installCheckPhase = ''
    runHook preInstallCheck
    HOME=$TMPDIR $out/bin/ansimuz --self-test
    runHook postInstallCheck
  '';

  passthru = { inherit pythonEnv; };

  meta = {
    description = "Lightweight TUI to stream music from YouTube Music and Spotify";
    homepage = "https://github.com/greenbugx/ANSImuz";
    license = lib.licenses.mit;
    mainProgram = "ansimuz";
    platforms = [ "x86_64-linux" ];
  };
}

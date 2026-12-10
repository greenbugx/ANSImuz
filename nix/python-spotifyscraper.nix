{
  lib,
  buildPythonPackage,
  fetchPypi,
  hatchling,
  httpx,
}:

buildPythonPackage rec {
  pname = "spotifyscraper";
  version = "3.9.2";
  pyproject = true;

  src = fetchPypi {
    inherit pname version;
    hash = "sha256-6ozyx0VjVAbaqBnlUEZ5zUoRGPjS9U/qwnQH0DNPs60=";
  };

  build-system = [ hatchling ];

  dependencies = [ httpx ];

  # Upstream tests hit the live Spotify web endpoints.
  doCheck = false;

  pythonImportsCheck = [ "spotify_scraper" ];

  meta = {
    description = "Extract public Spotify data without the official API";
    homepage = "https://github.com/AliAkhtari78/SpotifyScraper";
    license = lib.licenses.mit;
  };
}

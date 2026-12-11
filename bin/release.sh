#!/usr/bin/env bash
#
# Copyright (c) 2026 Process Builders Initiative
# SPDX-License-Identifier: MIT
#
# The steps of .github/workflows/release.yaml, one per command, so that a dry run, a person and the
# tests run exactly what a release runs. See decision 75 in the repository's DECISIONS.md for the
# release, and see decision 66 in the repository's DECISIONS.md for the engine it names.
#
#   bin/release.sh version [<tag>]          prints the version a tag releases, v2.0.0 -> 2.0.0;
#                                           without a tag the one the documents name
#   bin/release.sh source <version>         refuses a version the documents do not name as the
#                                           released one, and a commit which is not on main
#   bin/release.sh approval                 refuses an environment 'release' which lets a release
#                                           through without the approval of a reviewer
#   bin/release.sh engine                   refuses an engine pin which is no engine release
#   bin/release.sh notes <tag> <file>       writes the message of the annotated tag on GitHub
#   bin/release.sh stage <version> <dir>    builds, tests and deploys that version into <dir>/repository
#                                           and checks that exactly the published files arrived
#   bin/release.sh dependencies <dir>       refuses a staged POM which names a snapshot
#   bin/release.sh bundle <dir>             signs the staged files and packs them with their checksums
#                                           into <dir>/bundle.zip, the form Maven Central asks for
#   bin/release.sh rehearse <dir>           bundles with a throw-away key, compares the bundle with
#                                           what was staged, and uploads nothing
#   bin/release.sh upload <dir>             uploads <dir>/bundle.zip to Maven Central, waits for it
#
# A command which refuses says why and how to fix it on standard error, and on GitHub Actions in
# the job's summary as well, and ends with status 1. 'source', 'approval', 'engine' and 'notes' read
# GitHub, and 'engine' the engine's container registry; all but 'engine' need the GitHub CLI and a
# token in GH_TOKEN. 'bundle' needs the signing key in MAVEN_GPG_PRIVATE_KEY and its passphrase in
# MAVEN_GPG_PASSPHRASE, and 'upload' a user token of Maven Central's portal in
# MAVEN_CENTRAL_USERNAME and MAVEN_CENTRAL_TOKEN.
set -euo pipefail

root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
engine_repository="https://github.com/pbinitiative/zenbpm.git"
engine_image="ghcr.io/pbinitiative/zenbpm"
group="org.pbinitiative.zenbpm"
group_path="org/pbinitiative/zenbpm"
central="https://central.sonatype.com/api/v1/publisher"
deployments="https://central.sonatype.com/publishing/deployments"

refuse() {
  echo "$1" >&2
  if [ -n "${GITHUB_STEP_SUMMARY:-}" ]; then
    printf '%s\n\n' "$1" >>"$GITHUB_STEP_SUMMARY"
  fi
  exit 1
}

usage() {
  sed -n '/^#   bin\/release.sh version/,/^#   bin\/release.sh upload/p' "${BASH_SOURCE[0]}" | sed 's/^# \{0,1\}//' >&2
  exit 2
}

# The value of a property of the root POM, or nothing where it has none.
property() {
  local name="${1//./\\.}"
  sed -nE "s|^ *<${name}>([^<]*)</${name}> *$|\\1|p" "$root/pom.xml" | head -n 1
}

# Every file below the groupId of a Maven repository, as <artifactId>/<file name>, except what Maven
# adds to an upload itself: the metadata and the checksums.
published_files() {
  local repository="$1/$group_path"
  [ -d "$repository" ] || return 0
  find "$repository" -type f \
    ! -name 'maven-metadata*' ! -name '*.md5' ! -name '*.sha1' ! -name '*.sha256' ! -name '*.sha512' \
    -printf '%P\n' |
    sed -E 's#^([^/]+)/[^/]+/#\1/#' |
    sort
}

valid_version() {
  [[ "$1" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]]
}

version() {
  local tag="${1:-}"
  if [ -z "$tag" ]; then
    tag="v$(property released.version)"
  fi
  if ! [[ "$tag" =~ ^v([0-9]+\.[0-9]+\.[0-9]+)$ ]]; then
    refuse "A release tag reads v<major>.<minor>.<patch>, for example v2.0.0, but this one is '$tag'. Delete it and push a tag of that form."
  fi
  echo "${BASH_REMATCH[1]}"
}

# Reads GitHub's API: prints what the second argument selects of the answer. Ends with status 4 where
# GitHub does not know the thing, and with 1, after its message, where it gave no answer to rely on.
ask_github() {
  local answer
  if answer="$(gh api "$1" --jq "$2" 2>&1)"; then
    echo "$answer"
  elif [[ "$answer" == *"HTTP 404"* ]]; then
    return 4
  else
    echo "$answer" >&2
    return 1
  fi
}

source_of_the_release() {
  local version="$1" released commit status result=0
  released="$(property released.version)"
  if [ "$version" != "$released" ]; then
    refuse "The documents tell an application to take the release '$released', but this release would be '$version'. Set 'released.version' of the root pom.xml to $version, name that version where DocumentationTest asks for it, merge it, and tag the commit which says so."
  fi
  commit="$(git -C "$root" rev-parse HEAD)"
  # the commit as main sees it: 'identical' is main's newest one, and 'behind' an older one of main
  status="$(ask_github "repos/$repository/compare/main...$commit" '.status')" || result=$?
  if [ "$result" = 1 ]; then
    refuse "GitHub did not say whether the commit $commit is on main; the log holds its answer. Nothing is wrong with the tag: run the job again."
  fi
  case "$status" in
    identical | behind) ;;
    *) refuse "The commit $commit is not on main, where every change is reviewed and checked before a release holds it. Merge it, and tag the commit it has on main." ;;
  esac
  echo "The documents name $version as the release, and the commit $commit is on main."
}

approval() {
  local rules result=0 reviewers bypass restricted open_to
  local fix="The README's section 'Releasing' says how the environment is set up."
  rules="$(ask_github "repos/$repository/environments/release" \
    '[([.protection_rules[] | select(.type == "required_reviewers") | .reviewers[]] | length), .can_admins_bypass, (.deployment_branch_policy.custom_branch_policies // false)] | join(" ")')" || result=$?
  case "$result" in
    0) ;;
    4) refuse "This repository has no environment 'release'. GitHub would create it without any rule, and the release would be published without an approval. $fix" ;;
    *) refuse "GitHub did not say who approves a release; the log holds its answer. Nothing is wrong with the tag: run the job again." ;;
  esac
  read -r reviewers bypass restricted <<<"$rules"
  open_to="every branch and tag"
  if [ "$restricted" = "true" ]; then
    open_to="$(ask_github "repos/$repository/environments/release/deployment-branch-policies?per_page=100" \
      '([.branch_policies[] | .type + " " + .name] | sort | join(", ")) + (if .total_count > (.branch_policies | length) then " and more" else "" end)')" ||
      refuse "GitHub did not say what the environment 'release' is open to; the log holds its answer. Nothing is wrong with the tag: run the job again."
  fi
  if [ "$reviewers" = 0 ]; then
    refuse "The environment 'release' names no required reviewer, so the release would be published without an approval. $fix"
  fi
  if [ "$bypass" != "false" ]; then
    refuse "The environment 'release' lets an administrator publish a release past its reviewers. Switch off 'Allow administrators to bypass configured protection rules' in its settings. $fix"
  fi
  if [ "$open_to" != "tag v*" ]; then
    refuse "The environment 'release' has to be open to the tags 'v*' and to nothing else, because only such a tag may release. It is open to: ${open_to:-nothing}. $fix"
  fi
  echo "A release waits for the approval of a reviewer of the environment 'release'."
}

engine() {
  local version commit image listed tagged digest token
  version="$(property zenbpm.version)"
  commit="$(property zenbpm.commit)"
  image="$(property zenbpm.image)"
  local fix="Pin an engine release first, in the root pom.xml: 'zenbpm.version' is the engine's release tag (v<major>.<minor>.<patch>), 'zenbpm.commit' the commit that tag points at, and 'zenbpm.image' is $engine_image@sha256:<digest> with the digest of $engine_image:<tag>. Then copy the engine's contract of that commit, as the README's section 'Supported engine version' says."
  if [ -z "$version" ]; then
    refuse "The engine pin is no engine release: the root pom.xml names no 'zenbpm.version', and 'zenbpm.commit' $commit with 'zenbpm.image' $image is a build of the engine's main. A release of this adapter names an engine release as the engine it supports. $fix"
  fi
  if ! [[ "$version" =~ ^v[0-9]+\.[0-9]+\.[0-9]+$ ]]; then
    refuse "'zenbpm.version' of the root pom.xml is '$version', which names no engine release. $fix"
  fi
  # an annotated tag is listed twice, the second time as the commit it points at
  if ! listed="$(git ls-remote "$engine_repository" "refs/tags/$version" "refs/tags/$version^{}")"; then
    refuse "The tags of the engine could not be read from $engine_repository; run the check again."
  fi
  tagged="$(awk '{ commit = $1 } END { print commit }' <<<"$listed")"
  if [ -z "$tagged" ]; then
    refuse "The engine has no tag '$version', which 'zenbpm.version' of the root pom.xml names. $fix"
  fi
  if [ "$tagged" != "$commit" ]; then
    refuse "The engine's tag $version points at commit $tagged, but 'zenbpm.commit' of the root pom.xml is '$commit'. $fix"
  fi
  # the digest the registry names for the tag, which is the one 'docker pull' records; a registry
  # which answers nothing leaves it empty, and the check below refuses
  token="$(curl --silent --fail "https://ghcr.io/token?scope=repository:${engine_image#ghcr.io/}:pull" |
    sed -nE 's/.*"token":"([^"]+)".*/\1/p' || true)"
  digest="$(curl --silent --fail --head --header "Authorization: Bearer $token" \
    --header "Accept: application/vnd.oci.image.index.v1+json, application/vnd.docker.distribution.manifest.list.v2+json, application/vnd.oci.image.manifest.v1+json, application/vnd.docker.distribution.manifest.v2+json" \
    "https://ghcr.io/v2/${engine_image#ghcr.io/}/manifests/$version" |
    tr -d '\r' | sed -nE 's/^docker-content-digest: *(sha256:[0-9a-f]{64})$/\1/Ip' || true)"
  if [ -z "$digest" ]; then
    refuse "The engine's registry has no image $engine_image:$version. $fix"
  fi
  if [ "$image" != "$engine_image@$digest" ]; then
    refuse "The engine's image $engine_image:$version is $engine_image@$digest, but 'zenbpm.image' of the root pom.xml is '$image'. $fix"
  fi
  echo "The engine pin is the engine release $version: commit $commit, image $image."
}

notes() {
  local tag="$1" file="$2" reference object result=0
  reference="$(ask_github "repos/$repository/git/ref/tags/$tag" '.object.type + " " + .object.sha')" || result=$?
  if [ "$result" = 1 ]; then
    refuse "GitHub did not hand out the tag '$tag'; the log holds its answer. Nothing is wrong with the tag: run the job again."
  fi
  if [ "$result" != 0 ]; then
    refuse "This repository has no tag '$tag' on GitHub, so there is no message to publish as the release's notes. A release is made by pushing an annotated tag: git tag -a $tag, then git push origin $tag."
  fi
  object="${reference#* }"
  if [ "${reference%% *}" != "tag" ]; then
    refuse "The tag '$tag' is a lightweight tag, which carries no message for the release's notes. Delete it and push an annotated one: git tag -a $tag."
  fi
  # a signed tag carries its signature at the end of its message, which is no part of the notes
  gh api "repos/$repository/git/tags/$object" --jq '.message' |
    sed '/^-----BEGIN [A-Z ]*SIGNATURE-----$/,$d' >"$file"
  if [ -z "$(tr -d '[:space:]' <"$file")" ]; then
    refuse "The message of the tag '$tag' is empty, and it is what the release publishes as its notes. Delete the tag and push it again with its notes: git tag -a $tag."
  fi
  echo "The release's notes, from the message of the tag $tag:"
  cat "$file"
}

# Refuses a directory which does not hold exactly the files a release of the version publishes.
hold_every_file() {
  local expected staged
  expected="$("$root/bin/published-artifacts.sh" "$2")"
  staged="$(published_files "$1/repository")"
  if [ "$staged" != "$expected" ]; then
    refuse "$1 does not hold exactly the files a release of $2 publishes:
$(diff <(echo "$expected") <(echo "$staged") | sed -n 's/^< /    missing:    /p; s/^> /    unexpected: /p')"
  fi
}

stage() {
  local version="$1" target="$2" file
  if ! valid_version "$version"; then
    refuse "A release version reads <major>.<minor>.<patch>, but this one is '$version'."
  fi
  mkdir -p "$target/repository"
  target="$(cd "$target" && pwd)"
  if [ -n "$(ls -A "$target/repository")" ]; then
    refuse "$target/repository is not empty; a release is staged into an empty directory."
  fi
  # the full build of the reactor, every test and the coverage gate, and an upload at its end only
  # (the root POM's deployAtEnd), into a local directory; nothing reaches the local Maven
  # repository, where a release version would stand in for the one the registry holds
  (cd "$root" && mvn --batch-mode --no-transfer-progress --update-snapshots \
    -Drevision="$version" \
    -Dmaven.install.skip=true \
    -DaltDeploymentRepository="github::file://$target/repository" \
    deploy)
  hold_every_file "$target" "$version"
  echo "Staged $version in $target/repository:"
  while read -r file; do
    echo "    $file"
  done < <(published_files "$target/repository")
}

dependencies() {
  local staged="$1/repository" snapshots
  # shellcheck disable=SC2016 # the dollars are awk's
  snapshots="$(find "$staged/$group_path" -name '*.pom' -print0 | sort -z |
    xargs -0 awk '
      /<artifactId>/ { artifact = $0; gsub(/^[ \t]*<artifactId>|<\/artifactId>.*$/, "", artifact) }
      /<version>[^<]*-SNAPSHOT<\/version>/ {
        version = $0; gsub(/^[ \t]*<version>|<\/version>.*$/, "", version)
        file = FILENAME; sub(/.*\//, "", file)
        print "    " file ": " artifact " " version
      }')"
  if [ -n "$snapshots" ]; then
    refuse "A release depends on releases only, but the POMs it would publish name snapshots:
$snapshots
A snapshot changes under the release which names it. Set 'spi-for-java.version' and 'adapter-platform.version' of the root pom.xml to a release of VanillaBP on Maven Central, and every other version a POM names to a release."
  fi
  echo "No POM of the release names a snapshot."
}

# The version of a staged release, or a refusal where nothing is staged.
staged_version() {
  local parent="$1/repository/$group_path/zenbpm-vanillabp-adapter-parent" version
  version="$(find "$parent" -mindepth 1 -maxdepth 1 -type d -printf '%f\n' 2>/dev/null || true)"
  if ! valid_version "$version"; then
    refuse "$1 holds no staged release; run '$0 stage' first."
  fi
  echo "$version"
}

# Every variable named has to have a value; only the names are ever printed.
require() {
  local name missing=""
  for name in "$@"; do
    [ -n "${!name:-}" ] || missing="$missing $name"
  done
  if [ -n "$missing" ]; then
    refuse "These variables are empty:$missing. On GitHub they are secrets of the organisation, which the README's section 'Releasing' describes."
  fi
}

# The directory 'bundle' and 'rehearse' work in, the key in it included, ends with the script.
scratch=""
clean_up() {
  if [ -n "$scratch" ]; then
    gpgconf --homedir "$scratch/keys" --kill all 2>/dev/null || true
    rm -rf "$scratch"
  fi
}
trap clean_up EXIT

# The checksum alone, without a line break behind it, as the files on Maven Central have it.
checksum() {
  local sum
  sum="$("$1" <"$2")"
  printf '%s' "${sum%% *}"
}

bundle() {
  local version keys layout file
  version="$(staged_version "$1")"
  hold_every_file "$1" "$version"
  require MAVEN_GPG_PRIVATE_KEY MAVEN_GPG_PASSPHRASE
  scratch="$(mktemp -d)"
  keys="$scratch/keys"
  layout="$scratch/layout"
  mkdir -m 700 "$keys"
  mkdir "$layout"
  if ! gpg --homedir "$keys" --batch --quiet --import <<<"$MAVEN_GPG_PRIVATE_KEY"; then
    refuse "MAVEN_GPG_PRIVATE_KEY holds no key gpg can import. It is the armored export of the signing key: gpg --armor --export-secret-keys <key>."
  fi
  while read -r file; do
    file="$group_path/${file%%/*}/$version/${file#*/}"
    mkdir -p "$layout/$(dirname "$file")"
    cp "$1/repository/$file" "$layout/$file"
    if ! gpg --homedir "$keys" --batch --quiet --pinentry-mode loopback --passphrase-fd 3 \
      --armor --detach-sign --output "$layout/$file.asc" "$layout/$file" 3<<<"$MAVEN_GPG_PASSPHRASE"; then
      refuse "gpg could not sign $file. MAVEN_GPG_PASSPHRASE has to be the passphrase of the key in MAVEN_GPG_PRIVATE_KEY, and the key must not have expired."
    fi
    checksum md5sum "$layout/$file" >"$layout/$file.md5"
    checksum sha1sum "$layout/$file" >"$layout/$file.sha1"
  done < <(published_files "$1/repository")
  (cd "$layout" && zip --quiet --recurse-paths - org) >"$1/bundle.zip"
  echo "Signed the files of $version and packed them into $1/bundle.zip."
}

rehearse() {
  local keys unpacked version expected bundled file path error
  version="$(staged_version "$1")"
  scratch="$(mktemp -d)"
  keys="$scratch/keys"
  unpacked="$scratch/unpacked"
  mkdir -m 700 "$keys"
  mkdir "$unpacked"
  if ! error="$(gpg --homedir "$keys" --batch --quiet --pinentry-mode loopback --passphrase rehearsal \
    --quick-generate-key "A rehearsal which releases nothing" default default 1d 2>&1)"; then
    refuse "gpg could not make the throw-away key of the rehearsal: $error"
  fi
  # 'bundle' runs as a process of its own, as a release runs it, and this one keeps the key to check
  # the signatures with
  MAVEN_GPG_PRIVATE_KEY="$(gpg --homedir "$keys" --batch --quiet --pinentry-mode loopback \
    --passphrase rehearsal --armor --export-secret-keys)" \
    MAVEN_GPG_PASSPHRASE=rehearsal "${BASH_SOURCE[0]}" bundle "$1"
  unzip -q "$1/bundle.zip" -d "$unpacked"
  # a bundle signed with the throw-away key is nothing to keep beside the staged release
  rm "$1/bundle.zip"
  expected="$(published_files "$1/repository" | sed 'p; s/$/.asc/p; s/\.asc$/.md5/p; s/\.md5$/.sha1/' | sort)"
  bundled="$(cd "$unpacked" && find . -type f -printf '%P\n' |
    sed -E "s#^$group_path/([^/]+)/$version/#\1/#" | sort)"
  if [ "$bundled" != "$expected" ]; then
    refuse "The bundle does not hold exactly the staged files, each with its signature and its checksums:
$(diff <(echo "$expected") <(echo "$bundled") | sed -n 's/^< /    missing:    /p; s/^> /    unexpected: /p')"
  fi
  while read -r file; do
    path="$group_path/${file%%/*}/$version/${file#*/}"
    if ! cmp --silent "$1/repository/$path" "$unpacked/$path"; then
      refuse "The bundle changed $file."
    fi
    if ! gpg --homedir "$keys" --batch --quiet --verify "$unpacked/$path.asc" "$unpacked/$path" 2>/dev/null; then
      refuse "The signature of $file in the bundle does not fit the file."
    fi
    if ! cmp --silent <(checksum md5sum "$unpacked/$path") "$unpacked/$path.md5" ||
      ! cmp --silent <(checksum sha1sum "$unpacked/$path") "$unpacked/$path.sha1"; then
      refuse "A checksum of $file in the bundle does not fit the file."
    fi
  done < <(published_files "$1/repository")
  echo "The bundle holds the $(published_files "$1/repository" | wc -l) staged files unchanged, each signed and with its checksums."
}

# Calls the portal of Maven Central and prints its answer. Ends with status 1 where the portal refused
# the call, with 3 where it refused the token, and with 2 where nobody can tell what it made of the
# call. The token goes to curl through a file
# descriptor, because every process of a machine can read another one's arguments.
portal() {
  local answer status
  answer="$(curl --silent --show-error --max-time 600 --write-out '\n%{http_code}' \
    --config <(printf 'header = "Authorization: Bearer %s"\n' \
      "$(printf '%s:%s' "$MAVEN_CENTRAL_USERNAME" "$MAVEN_CENTRAL_TOKEN" | base64 --wrap 0)") "$@")" || return 2
  status="${answer##*$'\n'}"
  echo "${answer%$'\n'*}"
  case "$status" in
    2??) ;;
    401 | 403)
      echo "Maven Central answered $status: MAVEN_CENTRAL_USERNAME and MAVEN_CENTRAL_TOKEN are no user token which may publish $group." >&2
      return 3
      ;;
    4??)
      echo "Maven Central answered $status." >&2
      return 1
      ;;
    *)
      echo "Maven Central answered $status." >&2
      return 2
      ;;
  esac
}

upload() {
  local version answer deployment state="" deadline result=0
  version="$(staged_version "$1")"
  require MAVEN_CENTRAL_USERNAME MAVEN_CENTRAL_TOKEN
  if [ ! -s "$1/bundle.zip" ]; then
    refuse "$1 holds no bundle.zip; run '$0 bundle' first."
  fi
  # A deployment is published as a whole, so one artifact answers for all of it. A job which is run
  # again after its upload was published goes on with its next step. The portal is asked and not
  # repo1.maven.org, which keeps handing out a 'not found' for many minutes after the publication.
  answer="$(portal --max-time 60 "$central/published?namespace=$group&name=zenbpm-vanillabp-adapter-parent&version=$version")" || result=$?
  case "$result $answer" in
    "0 "*'"published":true'* | "0 "*'"published": true'*)
      echo "Maven Central holds $version already; nothing was uploaded."
      return
      ;;
    "0 "*'"published":false'* | "0 "*'"published": false'*) ;;
    *) refuse "Maven Central did not say whether it holds $version already, so nothing was uploaded; the log holds its answer. ${answer:-It sent nothing.} Once the reason is gone, run the job again." ;;
  esac
  deployment="$(portal --form "bundle=@$1/bundle.zip;type=application/octet-stream" \
    "$central/upload?name=zenbpm-vanillabp-adapter-$version&publishingType=AUTOMATIC")" || result=$?
  if [ "$result" = 2 ]; then
    refuse "Maven Central gave no answer to the upload of $version, and may have taken it all the same. Look at $deployments before you run this job again: where a deployment of $version is on its way, wait until it is published or failed."
  fi
  if [ "$result" != 0 ]; then
    refuse "Maven Central did not take the upload of $version: $deployment"
  fi
  if ! [[ "$deployment" =~ ^[0-9a-f-]{36}$ ]]; then
    refuse "Maven Central answered the upload of $version with no deployment id but: $deployment"
  fi
  echo "Uploaded $version as the deployment $deployment."
  # by the clock and not by the number of looks, because a look may take a minute itself; one which
  # gets no answer is made again
  deadline=$((SECONDS + ${CENTRAL_PATIENCE:-2700}))
  while ((SECONDS < deadline)); do
    result=0
    answer="$(portal --max-time 60 --request POST "$central/status?id=$deployment")" || result=$?
    case "$result" in
      0) state="$(sed -nE 's/.*"deploymentState" *: *"([A-Z]+)".*/\1/p' <<<"$answer")" ;;
      # no later look gets another answer, while any other refusal may pass
      3) refuse "Maven Central took the upload of $version, but refuses the token now, so nobody here sees how the deployment $deployment ends. Follow it at $deployments, correct the token, and run this job again once the deployment is published or failed." ;;
    esac
    case "$state" in
      PUBLISHED)
        echo "Maven Central published $version."
        return
        ;;
      FAILED)
        refuse "Maven Central refused the deployment $deployment and published nothing of it: $answer"
        ;;
    esac
    sleep "${CENTRAL_PAUSE:-20}"
  done
  refuse "The deployment $deployment of $version is still '${state:-unknown}'. Follow it at $deployments, and run this job again once it is published: it uploads nothing a second time then."
}

repository="${GITHUB_REPOSITORY:-pbinitiative/zenbpm-vanillabp-adapter}"
command="${1:-}"
shift || true
case "$command" in
  version) [ "$#" -le 1 ] || usage; version "${1:-}" ;;
  source) [ "$#" -eq 1 ] || usage; source_of_the_release "$1" ;;
  approval) [ "$#" -eq 0 ] || usage; approval ;;
  engine) [ "$#" -eq 0 ] || usage; engine ;;
  notes) [ "$#" -eq 2 ] || usage; notes "$1" "$2" ;;
  stage) [ "$#" -eq 2 ] || usage; stage "$1" "$2" ;;
  dependencies) [ "$#" -eq 1 ] || usage; dependencies "$1" ;;
  bundle) [ "$#" -eq 1 ] || usage; bundle "$1" ;;
  rehearse) [ "$#" -eq 1 ] || usage; rehearse "$1" ;;
  upload) [ "$#" -eq 1 ] || usage; upload "$1" ;;
  *) usage ;;
esac

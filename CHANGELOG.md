# Changelog

## [0.11.0](https://github.com/QuentinBtd/gerrit-branch-review/compare/v0.10.0...v0.11.0) (2026-12-11)


### Features

* create a source branch from an ordinary Change ([69ad38f](https://github.com/QuentinBtd/gerrit-branch-review/commit/69ad38f7be62fad345c6e34b3820416132093b62))
* create a source branch from an ordinary Change ([af6b981](https://github.com/QuentinBtd/gerrit-branch-review/commit/af6b981d992655a38c427e9ecfa4b32e8b94b5f7))


### Bug Fixes

* ask for a rebase before adopting what Submit would not fast-forward ([700223c](https://github.com/QuentinBtd/gerrit-branch-review/commit/700223c42c00f050224cf7e1cd72352e1cad28aa))
* check visibility before the branch lock and on the reloaded Change ([8613630](https://github.com/QuentinBtd/gerrit-branch-review/commit/8613630f2a59762d30b0606c1efd23f661ce7b47))
* keep adoption from touching reviewers and from misreporting a failed attach ([f484b47](https://github.com/QuentinBtd/gerrit-branch-review/commit/f484b474da7cb9e6a99e16615828a4700f6bf518))
* keep the Change number out of a failed attach and test the plain note ([22c5438](https://github.com/QuentinBtd/gerrit-branch-review/commit/22c5438c72769afec2b43dbe2b0f8cecc7da6e81))
* refuse adoption under MERGE_ALWAYS and of a Change updated meanwhile ([e530bff](https://github.com/QuentinBtd/gerrit-branch-review/commit/e530bffd1699f0c97f65a3f7084e7768d21b1c12))
* tighten what "Create source branch" accepts and how it fails ([17d6bd5](https://github.com/QuentinBtd/gerrit-branch-review/commit/17d6bd511bc6f8895409f3646dd3ae3222209ef3))

## [0.10.0](https://github.com/QuentinBtd/gerrit-branch-review/compare/v0.9.2...v0.10.0) (2026-12-08)


### Features

* support Gerrit 3.15 ([2e32ccb](https://github.com/QuentinBtd/gerrit-branch-review/commit/2e32ccb6c07017e1845984052f16a0fa59036298))
* support Gerrit 3.15 ([8d5a5c3](https://github.com/QuentinBtd/gerrit-branch-review/commit/8d5a5c303ed49094062f07e8e396b28162e49cdf))

## [0.9.2](https://github.com/QuentinBtd/gerrit-branch-review/compare/v0.9.1...v0.9.2) (2026-12-06)


### Bug Fixes

* **ui:** put the target branch label above the field ([8db7460](https://github.com/QuentinBtd/gerrit-branch-review/commit/8db7460714dc6bfd996bd3b64549a8102eadd483))
* **ui:** put the target branch label above the field ([5a5132b](https://github.com/QuentinBtd/gerrit-branch-review/commit/5a5132bd094f51000a3e449c26a037ab736db979))

## [0.9.1](https://github.com/QuentinBtd/gerrit-branch-review/compare/v0.9.0...v0.9.1) (2026-12-03)


### Bug Fixes

* **ui:** send the full ref and wait for the branch list in the target dialog ([7700867](https://github.com/QuentinBtd/gerrit-branch-review/commit/77008674982114862d34ae63891d680e58af3125))
* **ui:** use Gerrit's own dialog to change the target branch ([c6d071b](https://github.com/QuentinBtd/gerrit-branch-review/commit/c6d071bc13fa3fac834031acfab565a739f0315c))
* **ui:** use Gerrit's own dialog to change the target branch ([ea29b8e](https://github.com/QuentinBtd/gerrit-branch-review/commit/ea29b8e747cc49939fd8bebd698037f531e6ab9e))

## [0.9.0](https://github.com/QuentinBtd/gerrit-branch-review/compare/v0.8.2...v0.9.0) (2026-12-03)


### Features

* change the target branch of a review from the change page ([ee8ce3b](https://github.com/QuentinBtd/gerrit-branch-review/commit/ee8ce3b4ff075d615c91d217214553dba2c394cc))
* change the target branch of a review from the change page ([d70284a](https://github.com/QuentinBtd/gerrit-branch-review/commit/d70284a92c788c0c99218af4e253648a5d11117c))

## [0.8.2](https://github.com/QuentinBtd/gerrit-branch-review/compare/v0.8.1...v0.8.2) (2026-11-30)


### Bug Fixes

* **deps:** update dependency markdownlint-cli2 to v0.24.1 ([cc68004](https://github.com/QuentinBtd/gerrit-branch-review/commit/cc680045418662ccde95bbac9b6f51d3057a86a3))
* **deps:** update dependency markdownlint-cli2 to v0.24.1 ([59aded4](https://github.com/QuentinBtd/gerrit-branch-review/commit/59aded4570c0bd590af5c45e75c02d7a7c2c8023))
* **gerrit:** update gerrit 3.12 to v3.12.12 ([3393ae2](https://github.com/QuentinBtd/gerrit-branch-review/commit/3393ae23715838d31d796b203650b241fa34f280))
* **gerrit:** update gerrit 3.12 to v3.12.12 ([9636187](https://github.com/QuentinBtd/gerrit-branch-review/commit/963618711d2bdf5ad7f962cfaa2985223c11b6c9))
* **gerrit:** update gerrit 3.13 to v3.13.11 ([d975d28](https://github.com/QuentinBtd/gerrit-branch-review/commit/d975d28b07b305da5efff842b5dc464c119ab7dc))
* **gerrit:** update gerrit 3.13 to v3.13.11 ([80b841c](https://github.com/QuentinBtd/gerrit-branch-review/commit/80b841cbd4631590a2bd1f3a83d5888d9756b0fa))
* **gerrit:** update gerrit 3.14 to v3.14.6 ([83d7eda](https://github.com/QuentinBtd/gerrit-branch-review/commit/83d7edaa766c647af977fc51ba782d8bbcbd3b2a))
* **gerrit:** update gerrit 3.14 to v3.14.6 ([e180147](https://github.com/QuentinBtd/gerrit-branch-review/commit/e180147678412ad3ee6dbdf700f9a72a6502d2c5))

## [0.8.1](https://github.com/QuentinBtd/gerrit-branch-review/compare/v0.8.0...v0.8.1) (2026-11-21)


### Bug Fixes

* **gerrit:** update gerrit 3.14 to v3.14.5 ([b24be01](https://github.com/QuentinBtd/gerrit-branch-review/commit/b24be010f836dcbc07314b1bc70ef7403da46c8b))
* **gerrit:** update gerrit 3.14 to v3.14.5 ([7595b77](https://github.com/QuentinBtd/gerrit-branch-review/commit/7595b7791701e7127125b173d10b6a1796888f96))

## [0.8.0](https://github.com/QuentinBtd/gerrit-branch-review/compare/v0.7.1...v0.8.0) (2026-11-19)


### Features

* **docs:** embed the user documentation in the plugin JAR ([8a7f25a](https://github.com/QuentinBtd/gerrit-branch-review/commit/8a7f25a33cb9ac080df3e71d0feda98b1be34586))
* **docs:** embed the user documentation in the plugin JAR ([72fb729](https://github.com/QuentinBtd/gerrit-branch-review/commit/72fb7298a0eb8d02eb0860002ce9387abb21c739))

## [0.7.1](https://github.com/QuentinBtd/gerrit-branch-review/compare/v0.7.0...v0.7.1) (2026-11-18)


### Bug Fixes

* **ui:** reload the UI script after a plugin upgrade ([a9a852f](https://github.com/QuentinBtd/gerrit-branch-review/commit/a9a852fec208d1c77b00997870aafeea6f2ce60c))
* **ui:** reload the UI script after a plugin upgrade ([bd7bc69](https://github.com/QuentinBtd/gerrit-branch-review/commit/bd7bc6993c6cb4bee247ecb37464bf42ee9e70f7))

## [0.7.0](https://github.com/QuentinBtd/gerrit-branch-review/compare/v0.6.0...v0.7.0) (2026-11-18)


### Features

* **ui:** delete the source branch from a closed Change ([6fa078e](https://github.com/QuentinBtd/gerrit-branch-review/commit/6fa078e460ae4fff76c607d054e728dd6eaaf60d))
* **ui:** delete the source branch from a closed Change ([5f98403](https://github.com/QuentinBtd/gerrit-branch-review/commit/5f98403694380884e0370018e44ec68ac3e5aaab))
* **ui:** strike through the source branch once it is deleted ([6ca2b05](https://github.com/QuentinBtd/gerrit-branch-review/commit/6ca2b055b500bdc4817194e83097b022482be0f9))


### Bug Fixes

* **ui:** refuse source deletion in read-only projects and on restored Changes ([a785760](https://github.com/QuentinBtd/gerrit-branch-review/commit/a785760faf2ccb14f9ff7ad8973aa13da2133eb8))

## [0.6.0](https://github.com/QuentinBtd/gerrit-branch-review/compare/v0.5.1...v0.6.0) (2026-11-18)


### Features

* **ui:** show the source branch on the change page ([c514386](https://github.com/QuentinBtd/gerrit-branch-review/commit/c514386656b6886758fd1c875ffc3a5dc6a552e5))

## [0.5.1](https://github.com/QuentinBtd/gerrit-branch-review/compare/v0.5.0...v0.5.1) (2026-11-18)


### Bug Fixes

* **build:** prefix the plugin version with "v" in the manifest ([c8e94f0](https://github.com/QuentinBtd/gerrit-branch-review/commit/c8e94f09dcfd99f440f1f7f0fcb957ed8646a91c))
* **build:** prefix the plugin version with "v" in the manifest ([fbb9a35](https://github.com/QuentinBtd/gerrit-branch-review/commit/fbb9a35a3accf44acb11950070fe14f17658c084))

## [0.5.0](https://github.com/QuentinBtd/gerrit-branch-review/compare/v0.4.0...v0.5.0) (2026-11-16)


### Features

* **config:** make source commit comments configurable ([8ba452e](https://github.com/QuentinBtd/gerrit-branch-review/commit/8ba452ea5de28bd4be3bb9ad31fdc6d83e458e91))
* **sync:** publish source commit messages in change discussions ([8976a8b](https://github.com/QuentinBtd/gerrit-branch-review/commit/8976a8b2fec1486d52960468b6e1fec80d029320))


### Bug Fixes

* preserve skipped discussion baselines and WIP notifications ([6624b97](https://github.com/QuentinBtd/gerrit-branch-review/commit/6624b975317b07502b61b3188c1d7d162c12c712))
* **recovery:** sweep publication evidence of ended lifecycles ([91a9c17](https://github.com/QuentinBtd/gerrit-branch-review/commit/91a9c1745ba699fe9b20157393a2580655858f58))
* **sync:** bound source message evidence and baselines ([0d0892d](https://github.com/QuentinBtd/gerrit-branch-review/commit/0d0892dfc6abcbdbe573f43c4225fd70e9ed0d64))
* **sync:** never block synchronization on source commit discussions ([e349bf5](https://github.com/QuentinBtd/gerrit-branch-review/commit/e349bf5f569af5d9e91d664757571cc8f9ac9b0b))

## [0.4.0](https://github.com/QuentinBtd/gerrit-branch-review/compare/v0.3.0...v0.4.0) (2026-10-23)


### ⚠ BREAKING CHANGES

* **config:** a branch-review.config with enabled = true in a parent project (All-Projects included), previously ignored, now enables the plugin for all its descendants. Children opt out with enabled = false. Config updates naming a missing target branch are no longer rejected.

### Features

* **config:** inherit branch-review.config from parent projects ([f232055](https://github.com/QuentinBtd/gerrit-branch-review/commit/f2320551d9a13f236bddf85816dfd01eeeaad98f))
* **config:** inherit branch-review.config from parent projects ([9f830c3](https://github.com/QuentinBtd/gerrit-branch-review/commit/9f830c33a572a771ca43b228b4bd9c82540e3251))

## [0.3.0](https://github.com/QuentinBtd/gerrit-branch-review/compare/v0.2.1...v0.3.0) (2026-10-23)


### Features

* **config:** option to create Changes ready for review ([af87504](https://github.com/QuentinBtd/gerrit-branch-review/commit/af875049f5d73a2a286506ce5c82991ccac317e3))
* **config:** option to create Changes ready for review ([b2bde49](https://github.com/QuentinBtd/gerrit-branch-review/commit/b2bde491c2082777de17cd525b15b136513c8c07))

## [0.2.1](https://github.com/QuentinBtd/gerrit-branch-review/compare/v0.2.0...v0.2.1) (2026-10-23)


### Bug Fixes

* **sync:** release the worker slot before publishing the result ([c7407f8](https://github.com/QuentinBtd/gerrit-branch-review/commit/c7407f8fd27e2dbad04dede7750dcd91f5d02f16))
* **sync:** release the worker slot before publishing the result ([b7e5f81](https://github.com/QuentinBtd/gerrit-branch-review/commit/b7e5f81f44553b6838a5157349c37a6dcd6ad9ba))

## [0.2.0](https://github.com/QuentinBtd/gerrit-branch-review/compare/v0.1.0...v0.2.0) (2026-10-23)


### Features

* **config:** route source branches to several target branches ([a192c5b](https://github.com/QuentinBtd/gerrit-branch-review/commit/a192c5b7a20096a85fe5695b276882da81f365b4))
* **config:** route source branches to several target branches ([a593566](https://github.com/QuentinBtd/gerrit-branch-review/commit/a5935661b9901ab5901520d14e90d30abe799ef7))

## 0.1.0 (2026-10-22)


### Features

* initial branch-review Gerrit plugin ([035b0a7](https://github.com/QuentinBtd/gerrit-branch-review/commit/035b0a78fb0b22ca525b701233176628242000b4))
* **sync:** carry edits made in Gerrit back to the source branch ([d161b01](https://github.com/QuentinBtd/gerrit-branch-review/commit/d161b0157b69f908a39d0739c3965b03569b6140))


### Bug Fixes

* close fourth review round on concurrent moves, privacy and submit cost ([c2d551e](https://github.com/QuentinBtd/gerrit-branch-review/commit/c2d551e424339d7d5b050dd4bebf71795bcb4d27))
* close review findings on submit, repair, validation and queueing ([996071d](https://github.com/QuentinBtd/gerrit-branch-review/commit/996071ddd85a8c0ad5387ec3c63923b5e123ba58))
* close second review round on submit, targets, recovery and cleanup ([0ed4156](https://github.com/QuentinBtd/gerrit-branch-review/commit/0ed41569af8940ce59c8f9cef225186809e4cb36))
* close third review round on batch submit, cleanup, visibility and edits ([105ff12](https://github.com/QuentinBtd/gerrit-branch-review/commit/105ff1222bf21ea8d520db974c7ce3b7e0919d96))
* run manual sync on the executor and share singletons with SSH ([020fa33](https://github.com/QuentinBtd/gerrit-branch-review/commit/020fa33b7720f892872e39ed1875e9303b6b25b6))
* **sync:** let a force push override conflicting Gerrit edits ([18f8f25](https://github.com/QuentinBtd/gerrit-branch-review/commit/18f8f25eeecc72940910945506722a8c4cbe3672))
* **sync:** offer keeping the branch when an edit conflicts ([84e2589](https://github.com/QuentinBtd/gerrit-branch-review/commit/84e2589ab5b9b75928e15785fdb12551792e1526))
* **sync:** wait for running workers before the plugin stops ([3b4c161](https://github.com/QuentinBtd/gerrit-branch-review/commit/3b4c161737ac6d683d61c770112044100f48aa2f))

## Changelog

All notable changes to this project are documented in this file by
[Release Please](https://github.com/googleapis/release-please). The project follows
[Semantic Versioning](https://semver.org/spec/v2.0.0.html); see
[docs/releasing.md](docs/releasing.md) for the `0.x` policy.

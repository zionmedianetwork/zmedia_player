# Documentation Quick Start Guide

Welcome! This guide will help you find the right documentation for your needs.

---

## I Want To...

### Use ZMedia Player in My App
**→ Go to [`docs/api-reference/`](api-reference/)**

You'll find:
- Installation instructions
- Basic usage examples
- Complete API reference
- Configuration guides
- DRM setup
- Advanced features

**Start here:** [`docs/api-reference/README.md`](api-reference/README.md)

---

### Understand How It's Built
**→ Go to [`docs/implementation/`](implementation/)**

You'll find:
- Architecture overview
- Android native code (AndroidX Media3)
- iOS native code (AVPlayer)
- Testing strategies
- Security guidelines
- Better Player comparison

**Start here:** [`docs/implementation/README.md`](implementation/README.md)

---

### See What's Been Completed
**→ Go to [`docs/summary/`](summary/)**

You'll find:
- Complete feature list
- All phase summaries
- Test coverage report
- Production readiness status
- Development timeline

**Start here:** [`docs/summary/README.md`](summary/README.md)

---

## Quick Links

### Most Common Needs

| I Want To... | Go Here |
|--------------|---------|
| Get started with basic playback | [API Reference](api-reference/) |
| Set up DRM protection | [DRM Guide](api-reference/drm.md) |
| Enable Picture-in-Picture | [API Reference](api-reference/README.md) |
| Add Chromecast/AirPlay | [AirPlay Guide](api-reference/airplay.md) |
| Understand the architecture | [Implementation](implementation/README.md) |
| Run tests | [Testing Guide](implementation/testing.md) |
| See all features | [Features List](summary/features.md) |
| Check production readiness | [Production Status](summary/production-readiness.md) |

---

## Documentation Structure

```
docs/
│
├── README.md                    ← Start here for main index
│
├── api-reference/               ← For users
│   ├── README.md               ← API documentation hub
│   ├── events.md               ← All events and callbacks
│   ├── drm.md                  ← DRM setup guide
│   └── airplay.md              ← Casting guide
│
├── implementation/              ← For developers
│   ├── README.md               ← Implementation hub
│   ├── testing.md              ← Testing guide
│   ├── security.md             ← Security checklist
│   └── better-player-*.md      ← Comparison docs
│
└── summary/                     ← For overview
    ├── README.md               ← Summary hub
    ├── features.md             ← Complete feature list
    ├── phases.md               ← Development phases
    ├── test-coverage.md        ← Test results
    └── production-readiness.md ← Go-live checklist
```

---

## Quick Examples

### Basic Playback
```dart
import 'package:zmedia_player/zmedia_player.dart';

// Create controller
final controller = MediaController.create();

// Load and play
await controller.load(MediaItem(
  id: 'video1',
  title: 'My Video',
  url: 'https://example.com/video.mp4',
));
await controller.play();

// Use in widget
MediaPlayerWidget(controller: controller);
```

**More examples:** [API Reference](api-reference/)

---

### With DRM Protection
```dart
final drmItem = MediaItem(
  id: 'protected',
  title: 'Protected Content',
  url: 'https://example.com/video.mpd',
  drmConfig: DrmConfig.widevine(
    licenseUrl: 'https://license-server.com/license',
  ),
);
await controller.load(drmItem);
```

**DRM setup:** [DRM Guide](api-reference/drm.md)

---

## Documentation by Role

### For Flutter Developers
1. [Getting Started](api-reference/README.md)
2. [Player API](api-reference/README.md)
3. [Advanced Features](api-reference/README.md)
4. Example app in `/example` folder

### For Contributors
1. [Architecture Overview](implementation/README.md)
2. [Testing Guide](implementation/testing.md)
3. Platform-specific guides
4. [Security Audit](implementation/security.md)

### For Project Managers
1. [Feature List](summary/features.md) - Complete feature list
2. [Phase Summaries](summary/phases.md) - What was built
3. [Production Readiness](summary/production-readiness.md) - Go-live status
4. [Test Coverage](summary/test-coverage.md) - Quality metrics

---

## Can't Find What You Need?

1. Check the main index: [`docs/README.md`](README.md)
2. Look in the archive: `docs-archive/` (old files)
3. Search in the repository
4. [File an issue](https://github.com/zionmedianetwork/zmedia_player/issues)

---

## Documentation Status

**Status:** Complete and up-to-date

See the [root README](../README.md) for the current released version.

### Coverage
- All features documented
- All APIs explained
- Examples provided
- Architecture detailed
- Testing guide complete
- Security checklist done

### Platform Notes
- **iOS:** minimum iOS 13.0; the plugin supports both Swift Package Manager
  (`ios/zmedia_player/Package.swift`) and CocoaPods. Enable SPM once with
  `flutter config --enable-swift-package-manager`.
- **Android:** minimum SDK 23, compile SDK 35. The package brings AndroidX Media3 1.11.0;
  if your app declares ExoPlayer 2 itself, remove it — both on the classpath can break
  video rendering. See
  [ExoPlayer 2 on the classpath](api-reference/getting-started.md#exoplayer-2-on-the-classpath).
  Release builds: the package ships a minimal `consumer-rules.pro` and no longer forces global R8
  options on your app (it used to keep every class name and strip `Log.d/v/i`); see
  [Android release builds](api-reference/getting-started.md#android-release-builds-r8--obfuscation).

---

## Learning Paths

### Path 1: Quick Start (30 minutes)
1. Read [API Reference README](api-reference/README.md)
2. Run example app (`/example`)
3. Try basic playback
4. Explore features

### Path 2: Deep Dive (2-3 hours)
1. Review [Architecture](implementation/README.md)
2. Study [Implementation Guide](implementation/)
3. Read platform-specific docs
4. Run tests
5. Explore source code

### Path 3: Project Overview (15 minutes)
1. Read [Summary README](summary/README.md)
2. Review [Features List](summary/features.md)
3. Check [Production Readiness](summary/production-readiness.md)

---

## Tips

- **Use the README files** - Each folder has a README with an index
- **Follow the examples** - Code examples show best practices
- **Check cross-references** - Docs link to related content
- **Use the archive** - Old docs preserved in `docs-archive/`

---

## External Resources

- [Flutter Documentation](https://docs.flutter.dev/)
- [ExoPlayer Docs](https://exoplayer.dev/)
- [AVFoundation Guide](https://developer.apple.com/av-foundation/)
- [Better Player Package](https://pub.dev/packages/better_player)

---

**Happy coding!**

For questions or issues:
- [GitHub Issues](https://github.com/zionmedianetwork/zmedia_player/issues)
- [Discussions](https://github.com/zionmedianetwork/zmedia_player/discussions)

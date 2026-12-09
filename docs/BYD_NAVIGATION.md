# BYD navigation displays

Phone navigation arrows, next-turn distance and street names can appear on supported BYD displays. Ordinary operation requires no ADB, root, laptop or helper process. The map app must provide structured navigation metadata; compatibility is not guaranteed for every map app or version.

## Validated windshield path

Live guidance and street names were physically confirmed in both DiAuto and DiPlay on DiLink5.1 / Android13, firmware `BYD-AUTO/IVI/IVI:13/TP1A.220624.014/eng.build20260722.221155:user/release-keys`. The standalone output is restricted to that firmware and the verified stock receiver version10601004/signing certificate. Other firmware is not implicitly enabled by this result. Existing cluster/SOME-IP outputs remain available on supported factory services; the DiPlay contributor independently reported DiLink5.0 cluster/HUD operation.

## DiLink 5.0 (Android 12)

BLYD recognises DiLink 5.0 by its firmware name, not by one build: a BYD brand with a `DiLink5.0` product or device, as in `BYD-AUTO/DiLink5.0/DiLink5.0:12/SKQ1.230128.001/eng.build.<date>:user/release-keys` (Sealion 06, Seal 06, Song L, Qin L, Tang 2024; Qualcomm SM7325). The detection is in `hud/DiLink50.kt`. DiLink 5.1 keeps its exact-build behaviour.

**Dashboard map.** DiPlay drew its CarPlay cluster map on DiLink 5.0 (`…/eng.build.20251111.182747`) on the presentation display `shared_fission_bg_XDJAScreenProjection_0`; the base `fission_bg_XDJAScreenProjection` layer is hidden from apps there. A Sealion-class report (DiPlay #1069, `…/eng.build.20251231.210638`) lists only `shared_…_0` and `shared_…_1`, both 1920×720 with only the presentation flag, as displays 3 and 4. On DiLink 5.0 BLYD therefore picks `shared_…_0` first, then the usual DiLink 5 order, and draws the whole 1920×720 picture with DiPlay's DiLink 5.0 safe area (x 35–64 %, y 16–75 %). Because those layers are created at run time, BLYD waits for one to appear when it starts before them. The driver still chooses Small or Full screen navi on the dashboard: "Turn on by navi" shows arrows only. No ADB is needed. Untested with Android Auto on a DiLink 5.0 car. To tell the car's side from the phone's, Settings › Map behind the wheel › **Test picture** draws a test card through that same window with no phone connected and asks the driver whether it is there; the answer is kept in the report ("test picture: …").

**HUD and cluster arrows.** By default DiLink 5.0 uses the SOME/IP HUD service (`com.ts.car.someip.service`) and the AutoNavi broadcast to `com.byd.amapservice`, as on other firmware. DiPlay reports these working on DiLink 5.0 (its contributor; a Song L DM-i in DiPlay #636; a Sealion 06 until its "7.0 UI" update, after which its HUD stayed empty for a reason not yet known, DiPlay #1090). Their outcomes now reach the diagnostic report: bind, service start, gateway acceptance and each failure, once per change. A gateway that refuses the bind is retried with a back-off of up to a minute instead of every 300 ms.

**ClusterDebug experiment (opt-in).** The ClusterDebug receiver that drives the windshield on the validated DiLink 5.1 build is installed on DiLink 5.0 with the same version (10601004) and signing certificate (DiPlay #1069, #1090), but no DiLink 5.0 car has yet shown arrows through it. Where that exact receiver is present, Settings → Navigation offers **DiLink 5.0: try the DiLink 5.1 HUD route (experimental)** under the BYD HUD switch. While it is on, guidance goes only to that receiver and the SOME/IP HUD and cluster broadcast are paused, as on DiLink 5.1; turning it off switches back within seconds. The report says which route ran and logs "BYD navigation (DiLink 5.0 HUD experiment)" lines. A force-stop during the experiment is cleared on the next app start, even if the experiment has since been turned off.

**Report.** The section "BYD dashboard map and windshield HUD" lists every display (id, name, size, density, flags, type, owner), the display the map would use and why, the stock receivers with their versions and component state, and the HUD route in use.

## DiLink 3.0 cluster/HUD path

DiLink 3.0 (Android 10) ships the stock AutoNavi map service as `com.example.amapservice` instead of `com.byd.amapservice`. The cluster output sends the same AutoNavi standard broadcast to whichever of the two is installed. Arrow, next-turn distance, street name, roundabout icon and destination flag were physically confirmed on a Yuan Up, firmware `QKQ1.210910.001 release-keys` (board QCM6125). That HUD has no lane or ETA field.

Two DiLink 3.0 workarounds apply only to that package. Distances below 10 m are sent as 10 m, because the HUD otherwise shows a Chinese "now" caption (现在). Street names lose their diacritics, because the HUD font has no accented letters.

The app sends navigation-only broadcasts to the stock ClusterDebug receiver as its normal Android UID. Vendor output runs outside phone control callbacks. Street text uses the installed HAL's UTF-16LE chunk protocol, capped at48 UTF-16 units without splitting a surrogate pair. Output logs exclude street text.

While guidance is shown the navigation state is written again at most every 3.5 s, as the stock map does with its own guidance. The stock map sets that state to "not navigating" when the cluster projection display appears after start-up, when the driver changes the cluster's navi mode and when the map app starts; without the refresh the windshield kept the arrows hidden until the route was stopped and started again.

Normal route end, disconnect, disabling navigation output and stale guidance trigger cleanup. Force-stop/process kill may leave the last instruction visible until the app opens again; a recovery journal handles that next launch. There is no guaranteed process-independent expiry. Run only one projection app at a time.

Enable BYD navigation in settings. In DiAuto it is opt-in under Navigation; in DiPlay it is enabled by default when available. Debug-only receivers/demos require Android's DUMP permission and are absent from release manifests. Development starter and vendor-access experiments are not part of the production navigation path.

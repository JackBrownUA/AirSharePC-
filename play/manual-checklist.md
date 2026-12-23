# Manual Google Play steps (tick with [x] when done)

## Account
- [ ] Play Console developer account created and identity verified
- [ ] Contact e-mail set in developer profile

## Create the app
- [ ] App created: name, default language, App, Free
- [ ] Privacy policy published at a public https URL (Policy > App content)
- [ ] App access instructions entered (play/app-access.md)
- [ ] Ads declaration: No ads
- [ ] Content rating questionnaire completed (play/content-rating.md)
- [ ] Target audience set to 18+ and "not for children"
- [ ] Data safety form completed (play/data-safety.md)
- [ ] Advertising ID declaration: app does not use it
- [ ] All files access declaration submitted and approved (play/declarations/all-files-access.md)
- [ ] Foreground service (dataSync) declaration submitted with demo video (play/declarations/foreground-service.md)
- [x] Photo and video permissions removed from AndroidManifest.xml (declaration not required)

## Store listing
- [ ] Title, short description, full description entered for en-US (and ru-RU)
- [ ] App icon 512x512, feature graphic 1024x500, at least 2 phone screenshots uploaded
- [ ] Category Tools, contact details and privacy policy link set

## Build and test
- [ ] Play App Signing enabled; upload keystore backed up in two places
- [ ] Signed AAB from CI uploaded to Internal testing and tested on 2+ real devices
- [ ] Pre-launch report reviewed, no crashes or ANRs
- [ ] Field test in offline Wi-Fi without internet passed
- [ ] Closed test (12 testers for 14 days if personal account rule applies)

## Release
- [ ] Production release created, staged rollout 10% -> 100%

# IVAC OTP Bridge (Android 15 compatible)

## কী করে
- Sender ID `IVACBD` না হলে SMS উপেক্ষা করে।
- SMS-এ `for security` এবং `the following sequence when prompted` থাকতে হবে।
- `Nine_Six_One_Two_Three_Seven`-এর মতো ছয়টি ইংরেজি number word থেকে `961237` তৈরি করে।
- Worker-এ `POST /push` পাঠায়; `GET /pull` করে না।
- একই OTP ১০ মিনিটের মধ্যে দ্বিতীয়বার পাঠানো ঠেকায়। Worker Durable Object-ও duplicate/one-time consume নিয়ন্ত্রণ করে।
- Worker URL ও token Android EncryptedSharedPreferences-এ সংরক্ষণ করে।
- Connection test Worker root `/`-এ হয়; এতে pending OTP consume হয় না।

## প্রয়োজন
- Android 8.0+ (minSdk 26); Android 15 সমর্থিত।
- SMS permission দিতে হবে। অনুমতি না দিলে স্বয়ংক্রিয় SMS পড়া সম্ভব নয়।
- Cloudflare Worker-এ `OTP_BRIDGE_DO` binding, Durable Object migration এবং `BRIDGE_TOKEN` secret আগে থেকেই configured থাকতে হবে।

## Android Studio দিয়ে APK
1. ZIP extract করুন।
2. Android Studio → Open → `IVAC-OTP-Android` folder নির্বাচন করুন।
3. Gradle sync শেষ হতে দিন।
4. Run অথবা Build → Build APK(s)।
5. ফোনে APK install করে SMS permission দিন।
6. Worker URL ও Bridge Token দিন, তারপর Save & Test Connection চাপুন।
   - আপনার Worker URL-এর উদাহরণ: `https://ivac-otp-bridge.awesomeshantiraniroy.workers.dev`
   - Token এখানে বা GitHub-এ প্রকাশ করবেন না।

## GitHub দিয়ে APK build
1. GitHub-এ নতুন repository তৈরি করুন।
2. এই project-এর সব ফাইল repository-তে upload করুন; `.github/workflows/build-apk.yml`-ও রাখতে হবে।
3. Actions tab-এ `Build Android APK` workflow চালান (অথবা main branch-এ push করুন)।
4. সফল হলে workflow run-এর Artifacts থেকে `IVAC-OTP-Bridge-debug` ZIP নামিয়ে APK install করুন।

## গুরুত্বপূর্ণ
- Google Play-তে প্রকাশের ক্ষেত্রে SMS permission নীতিমালা কঠোর; এটি ব্যক্তিগত sideload/test build হিসেবে তৈরি।
- OTP SMS ও token গোপন রাখুন। Token কাউকে পাঠাবেন না।
- এটি debug APK workflow; Play Store release signing অন্তর্ভুক্ত নয়।

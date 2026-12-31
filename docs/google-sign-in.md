# Sign in with Google

With your own Google project, adults can sign in with Google on the YouTube tab of Kiosk Player. They then see their subscriptions, playlists and liked videos and can search YouTube. It is free and takes about ten minutes, once for all your kiosks.

You need your own project because Google gives each project a daily limit and its own access. Google may rename some of the menus below.

## 1. Create the project

1. Open [console.cloud.google.com](https://console.cloud.google.com/) and sign in.
2. Create a new project, for example "Kiosk Player".
3. Search for **YouTube Data API v3** and choose **Enable**.

## 2. Set up the consent screen

1. Open **Google Auth Platform** (or **APIs & Services > OAuth consent screen**) and choose **Get started**.
2. Enter a name and your email address. Choose **External** as the audience.
3. Under **Audience**, choose **Publish app**.

Do not skip the last step. While the app is in testing, Google ends each sign-in after 7 days.

## 3. Create the client

1. Open **Clients** (or **Credentials**) and create an **OAuth client ID**.
2. Choose **TVs and Limited Input devices** as the type. Other types do not work.
3. Copy the **client ID** and the **client secret**.

## 4. Enter it in Kiosk Satellite

1. Open the settings of Kiosk Player. Enter both values under **YouTube**. Remote Admin is the easiest place for this.
2. Open the **YouTube** tab on the kiosk and choose **Sign in with Google**.
3. Open [google.com/device](https://www.google.com/device) on your phone or computer, enter the code and allow the read access to YouTube.

Google warns that it has not checked the app. That is expected, since it is your own. Choose **Advanced** and continue.

## Who can use it

- Each adult signs in with their own account. The kiosk shows the account of the person who is active under **Users & Roles**.
- Adults are the people under **People** with **Parental lock applies** turned off. Children and guests never see the sign-in, the search or anybody's account. They only see the channels and playlists from the settings.
- While **People** is empty, everyone at the kiosk shares one account.

## Good to know

- The access is read only. The plugin cannot like, subscribe or comment.
- The sign-in is stored in the private folder of the plugin on that kiosk. **Sign out** on the YouTube tab takes the access back at Google too. You can also do that in your [Google account](https://myaccount.google.com/connections).
- Google allows 100 searches a day for each project.
- Videos still play with ads, also with YouTube Premium, because the embedded player does not know the account.
- Google does not give apps the recommendations of the start page, the history or "Watch later".

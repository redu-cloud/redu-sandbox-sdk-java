# Releasing

How a version of `cloud.redu:redu-sandbox-sdk` goes to Maven Central. A normal build (`mvn verify`) needs none of this:
only the `release` profile signs and uploads.

## Once

1. **The namespace.** `cloud.redu` is registered in the Central Portal (https://central.sonatype.com) and verified by a
   DNS TXT record on `redu.cloud`: the Portal shows a verification key when the namespace is added, that key goes into a
   TXT record of `redu.cloud`, and the Portal marks the namespace verified once it reads the record.
2. **A Central token.** In the Portal, generate a user token and put it into `~/.m2/settings.xml` as the server
   `central` (the `publishingServerId` of the release profile):

   ```xml
   <settings>
     <servers>
       <server>
         <id>central</id>
         <username>TOKEN_USERNAME</username>
         <password>TOKEN_PASSWORD</password>
       </server>
     </servers>
   </settings>
   ```

3. **A GPG key.** Central takes signed files only. Sign with your GPG key, and publish its public key to a key server
   Central reads, for example `gpg --keyserver keyserver.ubuntu.com --send-keys KEY_ID`.

## Each version

1. Set the version in `pom.xml`, in `ReduClient.VERSION` and in the README's install lines (`PublishReadyTest` fails
   when they differ).
2. `mvn verify`: every test passes.
3. `mvn -P release deploy`: builds the jar, the source jar and the javadoc jar, signs each with your GPG key
   (`-Dgpg.keyname=KEY_ID` picks the key; gpg asks for its passphrase), and uploads them to the Central Portal as one
   deployment. With `autoPublish` false the deployment waits there once it is validated: check it under Deployments in
   the Portal, then publish it (or drop it and deploy again).
4. Tag the released commit (`git tag v0.1.1`) and push the tag.

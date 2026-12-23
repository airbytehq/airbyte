---
products: cloud-plus
---

# Single sign on (SSO)

import Tabs from "@theme/Tabs";
import TabItem from "@theme/TabItem";
import CaptureHarFile from '../_partials/_capture-har-file.md';

Use Open ID Connect (OIDC) to log into Airbyte using an Identity Provider (IdP) like Okta or Entra ID/Active Directory.

SCIM provisioning is an add-on to SSO. After you set up SSO, see [SCIM provisioning](scim) to configure user and group provisioning.

:::note
SSO isn't available on the Cloud Standard plan. If your Standard organization already uses SSO, you keep it as long as you remain a paying customer. To compare plans, see [Airbyte's pricing page](https://airbyte.com/pricing).
:::

## Set up single sign on

Administrators must set up SSO before your organization can use it. The steps differ slightly depending on which IdP you use and whether you're on the Cloud or Self-Managed version of Airbyte. To get started, choose your identity provider below.

```mdx-code-block
import DocCardList from '@theme/DocCardList';

<DocCardList />
```

## Log into Airbyte using single sign on

<Tabs groupId="product">
<TabItem value="cloud" label="Cloud">

1. Visit [Airbyte Cloud](https://cloud.airbyte.com) and click **Continue with SSO**.

2. Type your **Company identifier**, then click **Continue with SSO**. Airbyte forwards you to your identity provider's login page. 

3. Log into your work account. Your IdP forwards you back to Airbyte Cloud, which logs you in.

</TabItem>
<TabItem value="self-managed" label="Self-Managed">

1. Access your self-managed instance of Airbyte at the URL your organization has set up. Airbyte automatically forwards you to your identity provider's login page.

2. Log into your IdP. Your IdP forwards you back to Airbyte, which logs you in.

</TabItem>
</Tabs>

:::note
If you were already logged into your company’s IdP somewhere else, you might not see a login screen. In this case, Airbyte forwards you directly to Airbyte's logged-in area.
:::

## SSO across multiple Airbyte Cloud organizations

### Some of your organizations use SSO and others don't

If Airbyte requires SSO for your email domain, use **Continue with SSO** and the company identifier for the organization you sign in through, even if you want to open an organization that doesn't use SSO. After you sign in, you can access the organizations where you already have permission.

### Multiple organizations verify the same email domain

Each organization can verify the same domain using its own DNS verification record. Verifying a domain doesn't activate SSO. More than one organization can use SSO for the same verified domain, but each needs a distinct company identifier. Setting up SSO in both doesn't give an existing account a second way to sign in. If Airbyte blocks activation because another organization uses the domain, [open a support ticket with Airbyte Support](https://support.airbyte.com/).

### An organization adds or removes SSO

When an organization activates SSO, users whose email domain requires it should sign in through that organization's identity provider, unless their account already uses another organization's SSO. Those accounts stay linked to their current provider. If you need to switch your account to a different provider, [open a support ticket](https://support.airbyte.com/).

Switching to SSO doesn't remove access to other organizations. If activation is blocked because users with that email domain also belong to other organizations, [open a support ticket](https://support.airbyte.com/).

Removing SSO doesn't remove organization permissions. Users who signed in through that organization may need to sign in again with the same email address. Another organization can still require SSO for the domain. If you're unable to sign in or regain access with the same email address, [open a support ticket](https://support.airbyte.com/).

### You leave the organization you sign in through

Leaving an organization doesn't automatically change how you sign in. If its identity provider still lets you sign in, you can use that sign-in method to open other organizations where you still have permission.

- **Your remaining organization uses SSO.** Its SSO doesn't automatically take over for your account. If you lose access to the original identity provider or can't sign in with the remaining organization's company identifier, [open a support ticket](https://support.airbyte.com/).
- **Your remaining organization doesn't use SSO.** Airbyte may still require SSO for your email domain, even though the remaining organization doesn't use it. If you lose access to your original sign-in method and can't use standard sign-in, [open a support ticket](https://support.airbyte.com/).

## Troubleshooting

If you contact [Airbyte Support](https://support.airbyte.com/) about an SSO login problem, including a HAR file and the details of the relevant network requests helps Airbyte diagnose your issue and turn around a resolution faster.

### Capture a HAR file

<CaptureHarFile />

### Find the authentication requests

SSO login sends your browser through a series of redirects between Airbyte and your identity provider. Capturing these requests shows where the login flow breaks down.

1. Open developer tools and click the **Network** tab, following the steps above to capture requests.

2. Select **Preserve log** (**Persist Logs** in Firefox). This is important for SSO, because the login flow redirects across multiple pages and domains, and requests are otherwise cleared on each redirect.

3. Reproduce the problem by attempting to log in with SSO.

4. Look for requests to your identity provider (for example, Okta or Entra ID) and to Airbyte's authentication endpoints, and for any request that returns a `4xx` or `5xx` status.

5. Click a failing request and review the **Response** and **Preview** tabs for error messages, and the **Headers** tab for the request details.

6. Include these requests, along with the HAR file, in your support submission.

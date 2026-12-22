---
products: cloud
---

# Install the Airbyte MCP

The Airbyte MCP is a hosted, remote MCP server. You don't need to install anything. Give your MCP client this URL and sign in with your Airbyte Cloud account.

To use the Airbyte MCP with self-managed Airbyte Core, see [Use the Airbyte MCP with Airbyte Core](self-managed.md).

```text
https://mcp.airbyte.com/mcp
```

## Read-only mode

To limit your agent's Airbyte access to read-only, use this URL instead:

```text
https://mcp.airbyte.com/mcp?read-only=true
```

In read-only mode, your agent only gets read-only tools. It can list and check your sources, destinations, and connections, read job logs, and answer questions. It can't create, change, or delete anything, and it can't run or cancel syncs. Use this URL anywhere these instructions use the main URL.

To leave read-only mode, switch your client back to the main URL or use the explicit `read-only=false` syntax. For more options, see [Advanced configuration](advanced-configuration.md).

## Prerequisites

- An [Airbyte Cloud](https://cloud.airbyte.com) account.
- An MCP client that supports remote MCP servers with OAuth and the Streamable HTTP transport.
- To read data directly from sources and destinations, an organization admin must [enable the context layer](../context-layer/manage-access.md). However, you can use the Airbyte MCP to manage pipelines without it.

## Sign in

The first time your client connects, it opens the Airbyte Cloud sign-in page in your browser. Sign in with the account you use for Airbyte Cloud and grant access.

If your organization uses [single sign-on](/platform/access-management/sso), select **Sign in with SSO** and enter your **Company identifier**. This is the same identifier you enter after you select **Continue with SSO** on the Airbyte Cloud sign-in page. If you don't know it, ask your Airbyte organization admin.

Your client finds the Airbyte MCP's authorization and token endpoints and registers itself automatically, so you only need the server URL. If your client has optional OAuth settings, like a client ID, client secret, authorization URL, or token URL, leave them blank.

Your client keeps you signed in while you use the Airbyte MCP. If you don't use it for 14 days, you may need to sign in again.

If you belong to more than one organization or workspace, the Airbyte MCP uses your default workspace. Ask your agent to list your workspaces or switch to a different one at any time.

### Check the callback URL

After you sign in, the Airbyte MCP sends your browser back to your client at its OAuth callback URL, also called a redirect URI. The sign-in page shows that URL so you can check where you're going before granting the client access. The Airbyte MCP compares the callback URL against its trusted list. Approval applies to the listed URLs, not to every URL on the domain.

- **Check where you’ll be redirected**: The callback matches the trusted list. The page still says, “Make sure you trust this URL before finishing sign-in.”
- **Unverified redirect destination**: The callback doesn't match the trusted list. This warning doesn't block sign-in.

  > This URL is not on Airbyte’s list of trusted MCP redirect destinations. Only continue if you recognize and trust it. Signing in grants this client access to your Airbyte Cloud account.

If you don't recognize the URL, close the sign-in window and check with your client provider. You don't need to verify the domain to use the client. If you develop the client, you can [request approval for its callback URLs](#request-approval-for-callback-urls).

A warning is different from an OAuth error. **Redirect URI is not registered for this client.** means the URL doesn't match the client's OAuth registration. The client developer needs to correct the callback configuration. Adding the URL to the trusted list doesn't fix a registration mismatch. If you see **The authorization request is invalid. Please start again from your MCP client.**, start a new sign-in from your client. If the error persists, check with your client provider.

### Request approval for callback URLs

If you develop an MCP client and control its callback domain, you can ask Airbyte to add its callback URLs to the trusted list.

1. Fill in the [Airbyte MCP domain verification form](https://github.com/airbytehq/PyAirbyte/issues/new?template=airbyte-mcp-domain-verification.yml):

   - **Company or app name**: Enter the name of your company or client.
   - **Domain to verify**: Enter the domain you control in lowercase, such as `example.com`.
   - **Redirect URIs**: Enter one exact HTTPS callback URL per line, up to 10 URLs on five hosts. Each URL must be on your domain or one of its subdomains and include a callback path other than `/`. Don't include wildcards, explicit ports, user information, query strings, or fragments.
   - **Public documentation link**: Enter an HTTPS link to your client or integration documentation that shows how the callback domain relates to your app.

   Submit the form to create a public issue. Don't include credentials or other private information.

2. When the issue shows **Add a DNS record to verify your domain**, add the DNS TXT record at the name in the comment, such as `_airbyte-mcp.example.com`. Set its value to the exact issue URL provided in the comment. This proves you control the domain for this request.
3. After the record is publicly visible, comment `/verify` on the issue. Airbyte checks the TXT record and verifies that the callback hosts resolve to public IP addresses and present valid TLS certificates.
4. Wait for review. **Domain verified** means the automated checks passed, not that your URLs are approved. An Airbyte maintainer reviews the request and, if approved, adds the exact URLs to the trusted list. The warning stops appearing for those URLs after the updated list is deployed.

If you see **Update your domain verification request**, fix the fields listed in the comment. If you see **Domain not verified yet**, fix the reported DNS or TLS problems, then comment `/verify` again. If you reach the 10-attempt limit, an Airbyte maintainer can still run `/verify`.

Keep the TXT record and valid TLS certificates in place while your URLs are listed. Airbyte rechecks them weekly. **Weekly domain verification failed** means a check didn't pass. Fix the problems in the issue comment. If the same request fails again at least six days later, Airbyte can post **Weekly domain verification still fails. Proposed removal:** with a link to a draft pull request. This doesn't remove the URLs automatically. If the check passes again, Airbyte posts “The weekly domain verification check passes again.”

For help with sign-in, contact [Airbyte Support](https://support.airbyte.com/). To report a security vulnerability, follow the [vulnerability disclosure policy](https://airbyte.com/security/vdp) rather than posting it in the public issue.

## Add the Airbyte MCP to your client

Expand your client below for setup instructions.

<details>
<summary>ChatGPT web</summary>

ChatGPT connects to remote MCP servers as custom apps in developer mode. Developer mode is available on ChatGPT Business, Enterprise, and education plans, and workspace admins control who can use it. For details, see [Developer mode and MCP apps in ChatGPT](https://help.openai.com/en/articles/12584461).

1. In [ChatGPT](https://chatgpt.com), confirm developer mode is on for your account. Go to **Settings** > **Apps** > **Advanced settings**.

2. Go to **Settings** > **Apps** and click **Create**.

3. Enter a name, like `Airbyte`, and enter the MCP server URL: `https://mcp.airbyte.com/mcp`.

4. Choose OAuth authentication.

5. Click **Scan Tools**. When prompted, sign in to Airbyte Cloud and grant access.

6. Click **Create**.

7. In a new conversation, add the Airbyte app and ask ChatGPT to use it. For example, _"Use Airbyte to list my connections."_

</details>

<details>
<summary>ChatGPT desktop</summary>

The ChatGPT desktop app uses the apps you add to your ChatGPT account. Follow the **ChatGPT web** instructions to add the Airbyte MCP in your browser, then start a new conversation in the desktop app and add the Airbyte app.

</details>

<details>
<summary>Claude web</summary>

Claude connects to remote MCP servers as custom connectors. For details, see [Get started with custom connectors using remote MCP](https://support.claude.com/en/articles/11175166-get-started-with-custom-connectors-using-remote-mcp).

1. In [Claude](https://claude.ai), go to **Customize** > **Connectors**.

2. Click **+** next to **Connectors**, then select **Add custom connector**.

3. Enter a name, like `Airbyte`, and enter the URL: `https://mcp.airbyte.com/mcp`.

4. Click **Add**, then click **Connect**.

5. Sign in to Airbyte Cloud and grant access.

On Team and Enterprise plans, an owner must first add the custom connector in **Organization settings** > **Connectors**. After that, each member finds it in **Customize** > **Connectors** and clicks **Connect**.

</details>

<details>
<summary>Claude Desktop</summary>

Custom connectors you add on Claude web are also available in Claude Desktop. Follow the **Claude web** instructions in Claude Desktop or in your browser. Claude connects to the Airbyte MCP from the cloud, so you don't need to edit a local configuration file.

</details>

<details>
<summary>Claude Code</summary>

1. Run the following command in your terminal.

   ```bash
   claude mcp add --transport http airbyte https://mcp.airbyte.com/mcp
   ```

2. Run Claude Code with `claude`.

3. Type `/mcp`, select **airbyte**, then select **Authenticate**. Your browser opens.

4. Sign in to Airbyte Cloud and grant access.

5. Return to Claude Code and start using the Airbyte MCP.

</details>

<details>
<summary>VS Code</summary>

[Click to install in VS Code](https://vscode.dev/redirect?url=vscode%3Amcp%2Finstall%3F%257B%2522name%2522%253A%2522airbyte%2522%252C%2522type%2522%253A%2522http%2522%252C%2522url%2522%253A%2522https%253A%252F%252Fmcp.airbyte.com%252Fmcp%2522%257D), or set it up manually.

To install from the command line, run:

```bash
code --add-mcp '{"name":"airbyte","type":"http","url":"https://mcp.airbyte.com/mcp"}'
```

To install with a configuration file, add this to `.vscode/mcp.json` in your workspace, or run **MCP: Open User Configuration** from the Command Palette to edit your user configuration.

```json
{
  "servers": {
    "airbyte": {
      "type": "http",
      "url": "https://mcp.airbyte.com/mcp"
    }
  }
}
```

VS Code detects that the server requires OAuth and opens your browser. Sign in to Airbyte Cloud and grant access. Tools from the Airbyte MCP are then available in Copilot Chat.

</details>

<details>
<summary>VS Code Insiders</summary>

[Click to install in VS Code Insiders](https://insiders.vscode.dev/redirect?url=vscode-insiders%3Amcp%2Finstall%3F%257B%2522name%2522%253A%2522airbyte%2522%252C%2522type%2522%253A%2522http%2522%252C%2522url%2522%253A%2522https%253A%252F%252Fmcp.airbyte.com%252Fmcp%2522%257D), or set it up manually.

To install from the command line, run:

```bash
code-insiders --add-mcp '{"name":"airbyte","type":"http","url":"https://mcp.airbyte.com/mcp"}'
```

To install with a configuration file, add this to `.vscode/mcp.json` in your workspace, or run **MCP: Open User Configuration** from the Command Palette to edit your user configuration.

```json
{
  "servers": {
    "airbyte": {
      "type": "http",
      "url": "https://mcp.airbyte.com/mcp"
    }
  }
}
```

VS Code Insiders detects that the server requires OAuth and opens your browser. Sign in to Airbyte Cloud and grant access. Tools from the Airbyte MCP are then available in Copilot Chat.

</details>

<details>
<summary>Cursor</summary>

[Click to install in Cursor](cursor://anysphere.cursor-deeplink/mcp/install?name=airbyte&config=eyJ1cmwiOiJodHRwczovL21jcC5haXJieXRlLmNvbS9tY3AifQ%3D%3D), or add this to `.cursor/mcp.json`:

```json
{
  "mcpServers": {
    "airbyte": {
      "url": "https://mcp.airbyte.com/mcp"
    }
  }
}
```

In **Cursor Settings** > **Tools and MCP**, find **airbyte** and click **Connect**. Sign in to Airbyte Cloud and grant access.

</details>

<details>
<summary>Other clients</summary>

The Airbyte MCP works with any client that supports remote MCP servers with OAuth and the Streamable HTTP transport. Use this server URL:

```text
https://mcp.airbyte.com/mcp
```

Many clients accept a JSON configuration like this. Key names vary by client, so check your client's documentation.

```json
{
  "mcpServers": {
    "airbyte": {
      "url": "https://mcp.airbyte.com/mcp"
    }
  }
}
```

When your client first connects, it detects that the server requires OAuth. It may open your browser automatically, or you may need to click a button to start sign-in. Sign in to Airbyte Cloud and grant access.

</details>

## Connect without a browser

<details>
<summary>Authenticate with an Airbyte application</summary>

Automated agents, scripts, and CI jobs can't complete a browser sign-in. Instead, they can authenticate with an Airbyte application's client ID and client secret. If a person uses the agent, [add the Airbyte MCP to your client](#add-the-airbyte-mcp-to-your-client) and sign in with a browser instead.

1. [Create an application](/platform/using-airbyte/configuring-api-access) and copy its client ID and client secret. The application acts with the permissions of the user who created it, so consider using a service account.

2. Send the client ID and client secret in the `Client-Id` and `Client-Secret` headers of every request to the Airbyte MCP. The Airbyte MCP exchanges them for a new access token on each request, so your agent doesn't need a token endpoint, an authorization endpoint, or to refresh tokens.

   ```json
   {
     "mcpServers": {
       "airbyte": {
         "url": "https://mcp.airbyte.com/mcp",
         "headers": {
           "Client-Id": "<CLIENT_ID>",
           "Client-Secret": "<CLIENT_SECRET>"
         }
       }
     }
   }
   ```

3. Optional: to choose a workspace or organization other than your default, add the `X-Airbyte-Workspace-Id` or `X-Airbyte-Organization-Id` header.

Don't enter the application's client ID and client secret in your client's OAuth settings. The Airbyte MCP only accepts them in request headers.

Treat the client secret like a password. Keep it out of version control, and use your client's secret storage or environment variables if it supports them.

:::note
You can also send an [access token](/platform/using-airbyte/configuring-api-access#step-2-get-an-access-token) in an `Authorization: Bearer <ACCESS_TOKEN>` header. Access tokens expire after 15 minutes, so only use this method if your agent or script requests new tokens on its own.
:::

</details>

## Next steps

- See what your agent can do in [Airbyte MCP tools](tools.md).
- Ask an organization admin to [enable the context layer](../context-layer/manage-access.md) so your agent can read data directly from sources and destinations.

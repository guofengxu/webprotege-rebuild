import type zhCN from "./zh-CN";

const enUS = {
  auth: {
    title: "Sign in",
    username: "Username",
    password: "Password",
    submit: "Sign in",
    usernameRequired: "Enter a username",
    passwordRequired: "Enter a password",
    passwordResetRequired: "An administrator must reset the password",
    adminRequired: "System administrator access is required",
    loginWithProvider: "Sign in with {name}",
    oidcUnlinked:
      "This enterprise account is not linked to a user. Contact an administrator.",
    oidcFailed: "Enterprise sign-in failed. Please try again",
  },
} satisfies typeof zhCN;

export default enUS;

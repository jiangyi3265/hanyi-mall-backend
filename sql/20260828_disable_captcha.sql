-- Disable graphical CAPTCHA validation for the management login and self-service registration.
UPDATE sys_config SET config_value = 'false', update_time = NOW()
WHERE config_key = 'sys.account.captchaEnabled';

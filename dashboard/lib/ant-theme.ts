import { theme, type ThemeConfig } from 'antd';

export function antTheme(dark: boolean): ThemeConfig {
  return {
    algorithm: dark ? theme.darkAlgorithm : theme.defaultAlgorithm,
    token: {
      fontFamily: 'system-ui, -apple-system, "Segoe UI", Tahoma, sans-serif',
      fontSize: 16,
      controlHeight: 44,
      borderRadius: 10,
      colorPrimary: '#00736d',
      colorLink: dark ? '#65dfd0' : '#006d68',
      colorLinkHover: dark ? '#a6eae1' : '#004f4b',
      colorError: '#b91c1c',
      colorErrorText: dark ? '#ffb3ad' : '#b42318',
      colorBorder: dark ? '#6d839c' : '#78899b',
      colorText: dark ? '#edf5ff' : '#132d48',
      colorTextSecondary: dark ? '#b1c4d9' : '#496078',
      colorTextDescription: dark ? '#b1c4d9' : '#496078',
      colorBgContainer: dark ? '#15273b' : '#ffffff',
      colorBgLayout: dark ? '#0c1929' : '#f1f5f9',
      motion: false,
    },
    components: {
      Statistic: { contentFontSize: 30, titleFontSize: 15 },
      Table: {
        headerBg: dark ? '#1d354d' : '#edf4f8',
        rowHoverBg: dark ? '#203d50' : '#effaf8',
      },
      // This console uses filled status Tags. Keep their text readable without
      // changing solid danger-button backgrounds elsewhere in the application.
      Tag: {
        colorSuccess: dark ? '#95de64' : '#237804',
        colorWarning: dark ? '#ffd666' : '#874d00',
        colorError: dark ? '#ffb3ad' : '#b42318',
      },
    },
  };
}

export const isDevBuild = (): boolean => import.meta.env.DEV;

export const isFeatureEnabled = (name: string): boolean => {
  const flag = (import.meta.env[`WXT_PUBLIC_${name}`] as string | undefined) ?? '';
  return ['1', 'true', 'TRUE', 'True'].includes(flag);
};

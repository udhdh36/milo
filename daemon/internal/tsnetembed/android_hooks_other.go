//go:build !linux && !android

package tsnetembed

func UpdatePlatformNetworkInterfaces(_ string) error {
	return nil
}

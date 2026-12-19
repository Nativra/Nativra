package io.github.nativra.sample.navigation

import androidx.compose.runtime.Composable
import io.github.nativra.sample.screens.physical.*
import io.github.nativra.navigation.AdaptiveNavHost
import io.github.nativra.navigation.AdaptiveNavHostController
import io.github.nativra.sample.screens.AdaptiveClickableScreen
import io.github.nativra.sample.screens.AlertDialogScreen
import io.github.nativra.sample.screens.BottomSheetScreen
import io.github.nativra.sample.screens.ButtonScreen
import io.github.nativra.sample.screens.CameraPickerScreen
import io.github.nativra.sample.screens.ContactsOtpScreen
import io.github.nativra.sample.screens.CupertinoIconsCatalogScreen
import io.github.nativra.sample.screens.DropDownScreen
import io.github.nativra.sample.screens.ExpandableFABScreen
import io.github.nativra.sample.screens.DatePickerScreen
import io.github.nativra.sample.screens.FilePickerScreen
import io.github.nativra.sample.screens.FilePreviewScreen
import io.github.nativra.sample.screens.HomeScreen
import io.github.nativra.sample.screens.ImagePickerScreen
import io.github.nativra.sample.screens.GeoMathScreen
import io.github.nativra.sample.screens.LimitationsScreen
import io.github.nativra.sample.screens.LiquidGlassScreen
import io.github.nativra.sample.screens.FileSaverScreen
import io.github.nativra.sample.screens.ShowcaseScreen
//import io.github.nativra.sample.screens.MapScreen
import io.github.nativra.sample.screens.NavigationBarScreen
import io.github.nativra.sample.screens.PermissionScreen
import io.github.nativra.sample.screens.ProgressBarScreen
import io.github.nativra.sample.screens.ScaffoldDemoScreen
import io.github.nativra.sample.screens.ShareScreen
import io.github.nativra.sample.screens.SliderScreen
import io.github.nativra.sample.screens.SwitchScreen
import io.github.nativra.sample.screens.TabsScreen
import io.github.nativra.sample.screens.TimePickerScreen
import io.github.nativra.sample.screens.ToolbarScreen
import io.github.nativra.sample.screens.TopBarDemoScreen
import io.github.nativra.sample.screens.WebViewScreen

@Composable
fun AppNavGraph(
    navController: AdaptiveNavHostController,
    onReset: () -> Unit = {},
) {
    AdaptiveNavHost(
        navController = navController,
        startDestination = Screen.Home.name
    ) {
        composable(Screen.PhysicalWifiVerification.name) {
            PhysicalWifiVerification(navigateBack = { navController.popBackStack() })
        }
        composable(Screen.PhysicalBluetoothVerification.name) {
            PhysicalBluetoothVerification(navigateBack = { navController.popBackStack() })
        }
        composable(Screen.PhysicalApnsVerification.name) {
            PhysicalApnsVerification(navigateBack = { navController.popBackStack() })
        }
        composable(Screen.PhysicalWebViewCameraVerification.name) {
            PhysicalWebViewCameraVerification(navigateBack = { navController.popBackStack() })
        }
        composable(Screen.Home.name) {
            HomeScreen(
                navigate = {
                    navController.navigate(it)
                },
                onReset = onReset,
            )
        }
        composable(Screen.Showcase.name) {
            ShowcaseScreen(
                navigateBack = {
                    navController.popBackStack()
                },
            )
        }
        composable(Screen.Dialog.name) {
            AlertDialogScreen(
                navigateBack = {
                    navController.popBackStack()
                }
            )
        }
        composable(Screen.BottomSheet.name) {
            BottomSheetScreen(
                navigateBack = {
                    navController.popBackStack()
                }
            )
        }
        composable(Screen.ProgressBar.name) {
            ProgressBarScreen(
                navigateBack = {
                    navController.popBackStack()
                }
            )
        }
        composable(Screen.Switch.name) {
            SwitchScreen(
                navigateBack = {
                    navController.popBackStack()
                }
            )
        }
        composable(Screen.Slider.name) {
            SliderScreen(
                navigateBack = {
                    navController.popBackStack()
                }
            )
        }
        composable(Screen.Button.name) {
            ButtonScreen(
                navigateBack = {
                    navController.popBackStack()
                }
            )
        }
        composable(Screen.DropDown.name) {
            DropDownScreen(
                navigateBack = {
                    navController.popBackStack()
                }
            )
        }
        composable(Screen.DatePicker.name) {
            DatePickerScreen(
                navigateBack = {
                    navController.popBackStack()
                }
            )
        }
        composable(Screen.TimePicker.name) {
            TimePickerScreen(
                navigateBack = {
                    navController.popBackStack()
                }
            )
        }
        composable(Screen.AdaptiveClickable.name) {
            AdaptiveClickableScreen(
                navigateBack = {
                    navController.popBackStack()
                }
            )
        }
        composable(Screen.FilePicker.name) {
            FilePickerScreen(
                navigateBack = {
                    navController.popBackStack()
                }
            )
        }
        composable(Screen.ImagePicker.name) {
            ImagePickerScreen(
                navigateBack = {
                    navController.popBackStack()
                }
            )
        }
        composable(Screen.ProfilePicture.name) {
            FileSaverScreen(
                navigateBack = {
                    navController.popBackStack()
                }
            )
        }
        composable(Screen.CameraPickerScreen.name) {
            CameraPickerScreen(
                navigateBack = {
                    navController.popBackStack()
                }
            )
        }
        composable(Screen.CupertinoIconsCatalog.name) {
            CupertinoIconsCatalogScreen(
                navigateBack = {
                    navController.popBackStack()
                }
            )
        }
        composable(Screen.Share.name) {
            ShareScreen(
                navigateBack = {
                    navController.popBackStack()
                }
            )
        }
        composable(Screen.WebView.name) {
            WebViewScreen(
                navigateBack = {
                    navController.popBackStack()
                }
            )
        }
        composable(Screen.Permission.name) {
            PermissionScreen(
                navigateBack = {
                    navController.popBackStack()
                }
            )
        }
//        composable(Screen.Map.name) {
//            MapScreen(
//                navigateBack = {
//                    navController.popBackStack()
//                }
//            )
//        }
        composable(Screen.NavigationBar.name) {
            NavigationBarScreen(
                navigateBack = {
                    navController.popBackStack()
                }
            )
        }
        composable(Screen.ScaffoldDemo.name) {
            ScaffoldDemoScreen(
                navigateBack = {
                    navController.popBackStack()
                }
            )
        }
        composable(Screen.TopBarDemo.name) {
            TopBarDemoScreen(
                navigateBack = {
                    navController.popBackStack()
                }
            )
        }
        composable(Screen.Tabs.name) {
            TabsScreen(
                navigateBack = {
                    navController.popBackStack()
                }
            )
        }
        composable(Screen.ExpandableFAB.name) {
            ExpandableFABScreen(
                navigateBack = {
                    navController.popBackStack()
                }
            )
        }
        composable(Screen.Toolbar.name) {
            ToolbarScreen(
                navigateBack = {
                    navController.popBackStack()
                }
            )
        }
        composable(Screen.LiquidGlass.name) {
            LiquidGlassScreen(
                navigateBack = {
                    navController.popBackStack()
                }
            )
        }
        composable(Screen.Geo.name) {
            GeoMathScreen(
                navigateBack = {
                    navController.popBackStack()
                }
            )
        }
        composable(Screen.Limitations.name) {
            LimitationsScreen(
                navigateBack = {
                    navController.popBackStack()
                }
            )
        }
        composable(Screen.FilePreview.name) {
            FilePreviewScreen(navigateBack = { navController.popBackStack() })
        }
        composable(Screen.ContactsOtp.name) {
            ContactsOtpScreen(navigateBack = { navController.popBackStack() })
        }
    }
}
